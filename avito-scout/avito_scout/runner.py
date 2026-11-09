"""Поиск по теме: все запросы × все ссылки поиска × N страниц.

Бережём домашний IP: один браузер и один поиск за раз, пауза между поисками
(cooldown), суточный лимит страниц, а после мягкой метки антибота (HTTP 439)
паузы между страницами удваиваются.
"""

import logging
import sqlite3
import threading
import time
from collections.abc import Callable
from datetime import datetime
from typing import TYPE_CHECKING

from . import parser
from .collect import save_listings
from .search_urls import default_base, page_url

if TYPE_CHECKING:
    from .fetcher import Page

log = logging.getLogger(__name__)

# Одновременно работает только один поиск: один браузер, один IP.
_lock = threading.Lock()


def plan(conn: sqlite3.Connection, topic_id: int, region: str) -> list[tuple[str, str | None]]:
    """Пары (ссылка-основа, запрос) для темы."""
    bases = [r["url"] for r in conn.execute("SELECT url FROM topic_sources WHERE topic_id = ?", (topic_id,))]
    queries = [r["text"] for r in conn.execute(
        "SELECT text FROM topic_queries WHERE topic_id = ? AND enabled = 1 ORDER BY id", (topic_id,))]
    if not queries and bases and all("q=" in b for b in bases):
        # Только ссылки с запросом внутри — ищем по ним как есть.
        return [(b, None) for b in bases]
    if not queries:
        # Без запросов не прочёсываем весь раздел услуг — ищем по названию темы.
        name = conn.execute("SELECT name FROM topics WHERE id = ?", (topic_id,)).fetchone()["name"]
        queries = [name]
    return [(b, q) for b in (bases or [default_base(region)]) for q in queries]


def run(conn: sqlite3.Connection, topic_id: int, open_page: Callable[[str], "Page"], *,
        region: str, pages_per_query: int, slow_down: Callable[[], None] | None = None) -> int:
    """Выполняет поиск, пишет прогресс в runs; возвращает id запуска."""
    run_id = conn.execute("INSERT INTO runs (topic_id) VALUES (?)", (topic_id,)).lastrowid
    pages = listings = new = 0
    status, message = "done", ""
    try:
        steps = plan(conn, topic_id, region)
        for i, (base, query) in enumerate(steps, 1):
            for n in range(1, pages_per_query + 1):
                conn.execute("UPDATE runs SET message = ? WHERE id = ?",
                             (f"запрос {i}/{len(steps)}" + (f" «{query}»" if query else "") + f", страница {n}", run_id))
                page = open_page(page_url(base, query, n))
                pages += 1
                if parser.is_blocked(page.status, page.html):
                    status, message = "blocked", f"Авито ограничил доступ (HTTP {page.status}) на {page.url}"
                    return run_id
                if page.status == 439:
                    log.warning("Мягкая метка антибота (439) на %s — замедляемся", page.url)
                    if slow_down:
                        slow_down()
                found = parser.parse_search(page.html)
                listings += len(found)
                new += save_listings(conn, topic_id, query, found)
                conn.execute("UPDATE runs SET pages = ?, listings = ?, new_sellers = ? WHERE id = ?",
                             (pages, listings, new, run_id))
                if len(found) < 20:  # последняя страница выдачи
                    break
    except Exception as e:  # noqa: BLE001 — любая ошибка браузера должна попасть в статус запуска
        log.exception("Поиск по теме %s упал", topic_id)
        status, message = "error", str(e)
    finally:
        conn.execute(
            """UPDATE runs SET finished_at = datetime('now'), status = ?, message = ?,
                   pages = ?, listings = ?, new_sellers = ? WHERE id = ?""",
            (status, message, pages, listings, new, run_id),
        )
    return run_id


def why_not_now(conn: sqlite3.Connection, cfg, now: datetime | None = None) -> str | None:
    """Причина, по которой поиск сейчас запускать нельзя; None — можно."""
    if _lock.locked():
        return "Другой поиск ещё идёт."
    now = now or datetime.utcnow()
    last = conn.execute("SELECT max(finished_at) AS t FROM runs WHERE finished_at IS NOT NULL").fetchone()["t"]
    if last:
        passed = max(0.0, (now - datetime.fromisoformat(last)).total_seconds() / 60)
        if passed < cfg.cooldown_min:
            return f"Пауза между поисками: ещё {int(cfg.cooldown_min - passed) + 1} мин."
    today = conn.execute("SELECT coalesce(sum(pages), 0) AS p FROM runs WHERE started_at >= ?",
                         (now.strftime("%Y-%m-%d 00:00:00"),)).fetchone()["p"]
    if today >= cfg.daily_pages:
        return f"Суточный лимит страниц ({cfg.daily_pages}) исчерпан — завтра."
    return None


def start_in_background(conn: sqlite3.Connection, topic_id: int, cfg) -> str | None:
    """Запускает поиск в отдельном потоке; возвращает причину отказа или None."""
    reason = why_not_now(conn, cfg)
    if reason:
        return reason
    if not _lock.acquire(blocking=False):
        return "Другой поиск ещё идёт."

    def work() -> None:
        from .fetcher import Browser

        try:
            with Browser(cfg.browser_dir, headless=cfg.headless, delay=cfg.delay) as browser:
                run(conn, topic_id, browser.open, region=cfg.region, pages_per_query=cfg.pages_per_query,
                    slow_down=browser.slow_down)
        except Exception:  # noqa: BLE001
            log.exception("Браузер не запустился")
            conn.execute(
                "INSERT INTO runs (topic_id, finished_at, status, message) VALUES (?, datetime('now'), 'error', ?)",
                (topic_id, "Браузер не запустился — см. журнал службы"),
            )
        finally:
            _lock.release()

    threading.Thread(target=work, daemon=True).start()
    return None


def is_running() -> bool:
    return _lock.locked()


def due_for_auto(conn: sqlite3.Connection, cfg, now: datetime | None = None) -> int | None:
    """Тема с включённым «раз в сутки», которую пора искать (дольше всех без поиска), или None."""
    now = now or datetime.utcnow()
    if not (cfg.auto_hours[0] <= now.hour < cfg.auto_hours[1]):
        return None
    row = conn.execute(
        """SELECT t.id, (SELECT max(started_at) FROM runs r WHERE r.topic_id = t.id) AS last
           FROM topics t WHERE t.auto_daily = 1
           ORDER BY last IS NOT NULL, last LIMIT 1"""
    ).fetchone()
    if row is None:
        return None
    if row["last"] and (now - datetime.fromisoformat(row["last"])).total_seconds() < 23 * 3600:
        return None
    return row["id"]


def start_scheduler(conn: sqlite3.Connection, cfg, interval: float = 60.0) -> threading.Thread:
    """Фоновый поток: раз в минуту запускает поиск по теме, которой пора."""

    def loop() -> None:
        while True:
            time.sleep(interval)
            try:
                topic_id = due_for_auto(conn, cfg)
                if topic_id is not None and why_not_now(conn, cfg) is None:
                    log.info("Авто-поиск по теме %s", topic_id)
                    start_in_background(conn, topic_id, cfg)
            except Exception:  # noqa: BLE001
                log.exception("Планировщик авто-поиска упал")

    t = threading.Thread(target=loop, daemon=True, name="auto-search")
    t.start()
    return t
