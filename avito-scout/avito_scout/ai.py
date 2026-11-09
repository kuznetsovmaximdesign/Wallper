"""ИИ-помощник: подбор поисковых запросов по описанию задачи.

Ключ берётся из ANTHROPIC_API_KEY (на мини-ПК — в /opt/avito-scout/avito-scout.env).
Без ключа функции честно говорят, что ИИ недоступен, — сервис работает и без него.
"""

import json
import os
import re

MODEL = "claude-opus-5-5"

_SYSTEM = """Ты помогаешь найти частных исполнителей и небольшие компании на Авито
(раздел «Предложения услуг»). По названию темы и описанию задачи составь поисковые
запросы — такие, какие люди пишут в строку поиска Авито: короткие, 2–4 слова,
по-русски, без кавычек и без города. Покрой разные формулировки одной и той же
услуги (профессия, действие, оборудование, разговорные названия), но не уходи в
соседние услуги и не добавляй запросы про продажу товаров. 5–10 запросов, самые
точные первыми. Не повторяй запросы, которые уже есть."""

_SCHEMA = {
    "type": "object",
    "properties": {
        "queries": {"type": "array", "items": {"type": "string"}, "minItems": 1, "maxItems": 12},
    },
    "required": ["queries"],
    "additionalProperties": False,
}


def available() -> bool:
    return bool(os.environ.get("ANTHROPIC_API_KEY"))


def _clean(q: str) -> str:
    q = re.sub(r"[\"«»“”]", "", q)
    return re.sub(r"\s+", " ", q).strip().lower()


def suggest_queries(name: str, description: str, existing: list[str]) -> list[str]:
    """Новые запросы для темы (без тех, что уже есть). Пустой список — если ИИ недоступен."""
    if not available():
        return []
    import anthropic

    client = anthropic.Anthropic()
    prompt = f"Тема: {name}\nЗадача: {description or '—'}\nУже есть запросы: {', '.join(existing) or 'нет'}"
    response = client.messages.create(
        model=MODEL,
        max_tokens=2000,
        system=_SYSTEM,
        messages=[{"role": "user", "content": prompt}],
        output_config={"format": {"type": "json_schema", "schema": _SCHEMA}},
    )
    if response.stop_reason == "refusal":
        return []
    text = next(b.text for b in response.content if b.type == "text")
    have = {_clean(q) for q in existing}
    out: list[str] = []
    for q in json.loads(text)["queries"]:
        q = _clean(q)
        if q and q not in have:
            have.add(q)
            out.append(q)
    return out
