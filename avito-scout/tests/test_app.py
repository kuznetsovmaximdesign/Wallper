from dataclasses import replace
from pathlib import Path

import pytest
from fastapi.testclient import TestClient

from avito_scout import config, db, parser, runner
from avito_scout.collect import executors, save_listings
from avito_scout.fetcher import Browser, Page, browser_env
from avito_scout.web import create_app

HTML = (Path(__file__).parent / "fixtures" / "search.html").read_text()


@pytest.fixture
def conn(tmp_path):
    return db.connect(tmp_path / "t.sqlite3")


def topic(conn, **kw) -> int:
    tid = conn.execute("INSERT INTO topics (name) VALUES ('Септик')").lastrowid
    for k, v in kw.items():
        conn.execute(f"UPDATE topics SET {k} = ? WHERE id = ?", (v, tid))
    return tid


def test_dedup_and_criteria(conn):
    tid = topic(conn)
    items = parser.parse_search(HTML)
    assert save_listings(conn, tid, "септик", items) == 6  # 7 объявлений, 6 учёток
    assert save_listings(conn, tid, "септик", items) == 0  # повторный поиск — новых нет
    rows = executors(conn, tid)
    assert len(rows) == 6
    bas = next(r for r in rows if r["key"] == "brands:bas500")
    assert len(bas["listings"]) == 2
    assert bas["badges"] == "Реквизиты проверены, Надёжный исполнитель"

    conn.execute("UPDATE topics SET min_rating = 4.7, min_reviews = 20 WHERE id = ?", (tid,))
    assert [r["key"] for r in executors(conn, tid)] == ["brands:bas500"]


def test_rejected_hidden_and_other_topics(conn):
    t1, t2 = topic(conn), topic(conn)
    items = parser.parse_search(HTML)
    save_listings(conn, t1, None, items)
    save_listings(conn, t2, None, items[:1])
    conn.execute("UPDATE topic_sellers SET status = 'rejected' WHERE topic_id = ? AND seller_key LIKE 'user:%'", (t1,))
    assert len(executors(conn, t1)) == 5
    assert len(executors(conn, t1, all_statuses=True)) == 6
    assert next(r for r in executors(conn, t2))["other_topics"] == str(t1)


def test_run_stops_on_block(conn):
    tid = topic(conn)
    conn.execute("INSERT INTO topic_queries (topic_id, text) VALUES (?, 'септик'), (?, 'канализация')", (tid, tid))
    opened = []

    def fake_open(url):
        opened.append(url)
        return Page(url, 200, HTML) if len(opened) == 1 else Page(url, 429, "Доступ ограничен")

    run_id = runner.run(conn, tid, fake_open, region="istra", pages_per_query=3)
    r = conn.execute("SELECT * FROM runs WHERE id = ?", (run_id,)).fetchone()
    # Первая страница короче 20 объявлений → следующий запрос, на нём блок → стоп.
    assert len(opened) == 2 and "istra" in opened[0]
    assert (r["status"], r["pages"], r["listings"], r["new_sellers"]) == ("blocked", 2, 7, 6)


def test_plan_never_scans_whole_category(conn):
    tid = topic(conn)
    assert runner.plan(conn, tid, "istra") == [("https://www.avito.ru/istra/predlozheniya_uslug", "Септик")]
    conn.execute("INSERT INTO topic_sources (topic_id, url) VALUES (?, 'https://www.avito.ru/istra/predlozheniya_uslug?q=septik&radius=30')", (tid,))
    assert runner.plan(conn, tid, "istra") == [("https://www.avito.ru/istra/predlozheniya_uslug?q=septik&radius=30", None)]
    conn.execute("INSERT INTO topic_sources (topic_id, url) VALUES (?, 'https://www.avito.ru/istra/predlozheniya_uslug?radius=30')", (tid,))
    assert [q for _, q in runner.plan(conn, tid, "istra")] == ["Септик", "Септик"]


def test_slow_down_doubles_and_caps(tmp_path):
    b = Browser(tmp_path, delay=(6.0, 14.0))
    b.slow_down()
    assert b.delay == (12.0, 28.0)
    for _ in range(5):
        b.slow_down()
    assert b.delay == (60.0, 120.0)


def test_browser_env_drops_proxy(monkeypatch):
    monkeypatch.setenv("HTTPS_PROXY", "http://127.0.0.1:1081")
    monkeypatch.setenv("all_proxy", "socks5://x")
    env = browser_env()
    assert "HTTPS_PROXY" not in env and "all_proxy" not in env and "PATH" in env


def client(tmp_path, password=""):
    cfg = replace(config.Config(), data_dir=tmp_path, password=password)
    return TestClient(create_app(cfg, db.connect(tmp_path / "w.sqlite3")))


def test_web_flow(tmp_path):
    c = client(tmp_path)
    r = c.post("/topics", data={"name": "Забор", "description": "Забор 40 м"})
    assert r.status_code == 200 and "Забор" in r.text
    tid = int(str(r.url).rsplit("/", 1)[1])
    r = c.post(f"/topics/{tid}/settings", data={
        "name": "Забор", "description": "", "min_rating": "4,5", "min_reviews": "10",
        "sources": "https://www.avito.ru/istra/predlozheniya_uslug?radius=30\n",
        "queries": "забор из профлиста\nзабор из профлиста\nустановка забора",
    })
    assert "установка забора" in r.text and r.text.count("забор из профлиста") == 1
    assert 'value="4.5"' in r.text
    assert c.get(f"/topics/{tid}/export.csv").text.startswith("﻿Исполнитель;")
    assert c.get("/topics/999").status_code == 404
    r = c.post(f"/topics/{tid}/settings", data={"name": "Забор", "sources": "http://192.168.3.1/"})
    assert r.status_code == 400
    assert "radius=30" in c.get(f"/topics/{tid}").text


def test_password(tmp_path):
    c = client(tmp_path, password="s3cret")
    assert c.get("/").status_code == 401
    assert c.get("/", auth=("max", "wrong")).status_code == 401
    assert c.get("/", auth=("max", "s3cret")).status_code == 200


def test_cooldown_and_daily_budget(conn):
    from datetime import datetime, timedelta

    cfg = replace(config.Config(), cooldown_min=10, daily_pages=5)
    tid = topic(conn)
    assert runner.why_not_now(conn, cfg) is None
    now = datetime(2026, 11, 9, 12, 0, 0)
    conn.execute("INSERT INTO runs (topic_id, started_at, finished_at, status, pages) VALUES (?, ?, ?, 'done', 3)",
                 (tid, "2026-11-09 11:55:00", "2026-11-09 11:56:00"))
    assert "Пауза" in runner.why_not_now(conn, cfg, now)
    assert runner.why_not_now(conn, cfg, now + timedelta(minutes=10)) is None
    conn.execute("INSERT INTO runs (topic_id, started_at, finished_at, status, pages) VALUES (?, ?, ?, 'done', 2)",
                 (tid, "2026-11-09 09:00:00", "2026-11-09 09:01:00"))
    assert "Суточный лимит" in runner.why_not_now(conn, cfg, now + timedelta(minutes=10))


def test_run_reports_progress_and_slows_down_on_439(conn):
    tid = topic(conn)
    seen = []

    def fake_open(url):
        seen.append(conn.execute("SELECT message FROM runs ORDER BY id DESC LIMIT 1").fetchone()["message"])
        return Page(url, 439, HTML)

    slowed = []
    run_id = runner.run(conn, tid, fake_open, region="istra", pages_per_query=1, slow_down=lambda: slowed.append(1))
    assert seen == ["запрос 1/1 «Септик», страница 1"]
    assert slowed == [1]
    r = conn.execute("SELECT * FROM runs WHERE id = ?", (run_id,)).fetchone()
    assert (r["status"], r["message"]) == ("done", "")


def test_due_for_auto(conn):
    from datetime import datetime

    cfg = config.Config()
    tid = topic(conn)
    day = datetime(2026, 11, 9, 12, 0, 0)
    assert runner.due_for_auto(conn, cfg, day) is None  # авто выключен
    conn.execute("UPDATE topics SET auto_daily = 1 WHERE id = ?", (tid,))
    assert runner.due_for_auto(conn, cfg, day) == tid  # ни разу не искали
    assert runner.due_for_auto(conn, cfg, datetime(2026, 11, 9, 3, 0, 0)) is None  # ночью не ищем
    conn.execute("INSERT INTO runs (topic_id, started_at, finished_at, status) VALUES (?, '2026-11-09 10:00:00', '2026-11-09 10:02:00', 'done')", (tid,))
    assert runner.due_for_auto(conn, cfg, day) is None  # искали 2 часа назад
    assert runner.due_for_auto(conn, cfg, datetime(2026, 11, 10, 12, 0, 0)) == tid


def test_new_marks_and_sorting(conn):
    tid = topic(conn)
    items = parser.parse_search(HTML)
    save_listings(conn, tid, None, items[:3])
    conn.execute("UPDATE topic_sellers SET first_seen = '2026-11-01 10:00:00' WHERE topic_id = ?", (tid,))
    save_listings(conn, tid, None, items[3:])
    rows = executors(conn, tid, since="2026-11-05 00:00:00")
    assert {r["key"] for r in rows if r["is_new"]} == {i.seller_key for i in items[3:]}
    by_listings = executors(conn, tid, sort="listings")
    assert by_listings[0]["key"] == "brands:bas500"
    assert executors(conn, tid, sort="bogus")[0]["key"] == by_listings[0]["key"]  # неизвестная сортировка = по рейтингу


def test_web_suggest_delete_and_blocker(tmp_path, monkeypatch):
    from avito_scout import ai

    c = client(tmp_path)
    r = c.post("/topics", data={"name": "Септик", "description": "Установить септик"})
    tid = int(str(r.url).rsplit("/", 1)[1])
    monkeypatch.setattr(ai, "suggest_queries", lambda name, desc, existing: ["монтаж септика", "автономная канализация"])
    r = c.post(f"/topics/{tid}/suggest")
    assert "ИИ добавил запросов: 2" in r.text and "автономная канализация" in r.text
    monkeypatch.setattr(ai, "suggest_queries", lambda *a: (_ for _ in ()).throw(RuntimeError("401 bad key")))
    assert "ИИ не ответил: 401 bad key" in c.post(f"/topics/{tid}/suggest").text
    r = c.post(f"/topics/{tid}/settings", data={"name": "Септик", "auto_daily": "1"})
    assert 'name="auto_daily" value="1" checked' in r.text
    r = c.post(f"/topics/{tid}/delete")
    assert r.status_code == 200 and c.get(f"/topics/{tid}").status_code == 404
