#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
《棕色尘埃 2》多源免密钥兑换码聚合器。

采集源（任一单源超时或改版均独立容错，不影响整体产出）：
  1. official       : 官网公告 API (https://webapi.browndust2.com/api/notices)
  2. gamewith       : 日本 GameWith 兑换码专页 (https://gamewith.jp/browndust2/522280)
  3. browndust2meta : browndust2meta.com/codes
  4. bd2db          : browndust2-db.souseha.com/en
  5. browndust2wiki : browndust2.wiki/codes/
  6. gamekee        : www.gamekee.com/v1/game/cdk2/queryByServerIdPageList

产出 JSON Schema (schemaVersion = 1):
{
  "schemaVersion": 1,
  "updatedAt": 1798769500,
  "items": [
    {
      "code": "2027HNYMASTER",
      "reward": "抽抽乐券 ×10",
      "rewardEn": "Draw Ticket ×10",
      "endAt": 1799074799,
      "sources": ["official", "gamewith"]
    }
  ]
}
"""
from __future__ import annotations

import argparse
import calendar
import concurrent.futures
import datetime
import json
import os
import re
import sys
import time
from typing import Any

import requests
from bs4 import BeautifulSoup

SCHEMA_VERSION = 1
RETENTION_EXPIRED_SECONDS = 21 * 86400  # 保留最近 21 天内过期的码便于界面对照核对

UA_DESKTOP = (
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
    "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
)
UA_ANDROID = "Mozilla/5.0 (Linux; Android 14) BD2ToolsBox"
UA_CRAWLER = "Googlebot/2.1"

CODE_TOKEN_RE = re.compile(r"^[A-Z0-9]{6,24}$")
BLACKLIST_CODES = frozenset({
    "BD2LIVE", "BD2STORE", "BD2OFFICIAL", "BROWNDUST2",
    "AVAILABLE", "EXPIRED", "REDEEM", "COUPON", "COUPONS",
    "NOTICE", "UPDATE", "DEFAULT", "LOADING", "UNKNOWN",
})

MONTH_MAP = {
    "jan": 1, "january": 1,
    "feb": 2, "february": 2,
    "mar": 3, "march": 3,
    "apr": 4, "april": 4,
    "may": 5,
    "jun": 6, "june": 6,
    "jul": 7, "july": 7,
    "aug": 8, "august": 8,
    "sep": 9, "sept": 9, "september": 9,
    "oct": 10, "october": 10,
    "nov": 11, "november": 11,
    "dec": 12, "december": 12,
}


def is_valid_coupon_code(raw: str) -> bool:
    c = (raw or "").strip().upper()
    if not CODE_TOKEN_RE.fullmatch(c):
        return False
    if c in BLACKLIST_CODES or c.isdigit():
        return False
    if not any("A" <= ch <= "Z" for ch in c):
        return False
    return True


def translate_jp_reward(jp_text: str) -> tuple[str, str]:
    """将 GameWith 的日文奖励文本转换为 (简体中文, English)。"""
    raw = re.sub(r"\s+", " ", (jp_text or "").strip())
    if not raw:
        return "", ""

    zh_parts: list[str] = []
    en_parts: list[str] = []

    m_draw = re.search(r"(?:1回)?ガチャ券\s*[x×*]\s*(\d+)", raw, re.I)
    if m_draw:
        n = m_draw.group(1)
        zh_parts.append(f"抽抽乐券 ×{n}")
        en_parts.append(f"Draw Ticket ×{n}" if n == "1" else f"{n} Draw Tickets")

    m_dia = re.search(r"(?:無料)?ダイヤ\s*[x×*]\s*(\d+)", raw, re.I)
    if m_dia:
        n = m_dia.group(1)
        zh_parts.append(f"钻石 ×{n}")
        en_parts.append(f"{n} Free Dia")

    m_powder = re.search(r"製錬粉\s*[x×*]\s*(\d+)\s*万", raw, re.I)
    if m_powder:
        w = int(m_powder.group(1))
        zh_parts.append(f"{w}万精炼粉末")
        en_parts.append(f"{w * 10}k Refining Powder")

    m_scroll5 = re.search(r"最高級スカウト契約書\s*[x×*]\s*(\d+)", raw, re.I)
    if m_scroll5:
        n = m_scroll5.group(1)
        zh_parts.append(f"5星招募券 ×{n}")
        en_parts.append(f"5★ Recruit Scroll ×{n}")

    m_deko = re.search(r"デココイン\s*[x×*]\s*(\d+)", raw, re.I)
    if m_deko:
        n = m_deko.group(1)
        zh_parts.append(f"{n}装饰币")
        en_parts.append(f"{n} Deco Coins")

    if "毒蛇の手" in raw:
        zh_parts.append("UR 毒蛇之手")
        en_parts.append("UR Venomous Touch")

    if "コーヒー" in raw or "アバター" in raw:
        zh_parts.append("广场装饰道具")
        en_parts.append("Avatar Deco Item")

    if zh_parts:
        return " + ".join(zh_parts), " + ".join(en_parts)
    return raw, ""


def translate_en_reward_to_zh(en_text: str) -> str:
    """将常见英文奖励描述转换为简洁的中文描述。"""
    raw = re.sub(r"\s+", " ", (en_text or "").strip())
    if not raw:
        return ""
    m_draw = re.search(r"(?:Draw\s*Ticket(?:\(s\))?\s*[x×*]?\s*(\d+)|(\d+)\s*Draw\s*Tickets?)", raw, re.I)
    if m_draw:
        n = m_draw.group(1) or m_draw.group(2)
        if len(raw) <= 36:
            return f"抽抽乐券 ×{n}"
    m_dia = re.search(r"(\d+)\s*(?:Free\s*)?(?:Dia|Diamonds?)", raw, re.I)
    if m_dia and len(raw) <= 28:
        return f"钻石 ×{m_dia.group(1)}"
    return ""


def parse_jst_month_day_expiry(text: str, ref_utc: datetime.datetime) -> int:
    """解析日站形如 '1/31(日) 23:59まで' 或 '1/4(月)まで' 的 JST (UTC+9) 截止时间。"""
    if not text or "不明" in text or "無期限" in text:
        return 0
    m = re.search(r"(?:(202\d)\s*[/年]\s*)?(\d{1,2})\s*[/月]\s*(\d{1,2})", text)
    if not m:
        return 0
    year = int(m.group(1)) if m.group(1) else ref_utc.year
    month = int(m.group(2))
    day = int(m.group(3))
    if not m.group(1):
        # 跨年推断：例如 12 月看到 1/31 算次年；1 月看到 12/31 算上年
        if ref_utc.month >= 11 and month <= 2:
            year = ref_utc.year + 1
        elif ref_utc.month <= 2 and month >= 11:
            year = ref_utc.year - 1
    hm = re.search(r"(\d{1,2}):(\d{2})", text)
    hour = int(hm.group(1)) if hm else 23
    minute = int(hm.group(2)) if hm else 59
    try:
        jst = datetime.timezone(datetime.timedelta(hours=9))
        dt = datetime.datetime(year, month, day, hour, minute, 59, tzinfo=jst)
        return int(dt.timestamp())
    except ValueError:
        return 0


def parse_iso_or_en_expiry(text: str) -> int:
    """解析 'Until 2027-01-31' 或 'Until Dec 31, 2026, 14:59 UTC' 或 '2027年1月4日 22:59'。"""
    if not text:
        return 0
    low = text.lower()
    if "long-lived" in low or "no expiry" in low or "permanent" in low:
        return 0

    # 1. 中文日期：2027年1月4日（一）22:59（官网简中公告通常为北京时间 UTC+8，若写明 UTC/KST 则按对应时区）
    zh_matches = list(re.finditer(
        r"(202\d)\s*年\s*(\d{1,2})\s*月\s*(\d{1,2})\s*日[^\d\n]{0,6}(?:(\d{1,2}):(\d{2}))?",
        text,
    ))
    if zh_matches:
        last = zh_matches[-1]
        y, mo, d = int(last.group(1)), int(last.group(2)), int(last.group(3))
        hh = int(last.group(4)) if last.group(4) is not None else 23
        mm = int(last.group(5)) if last.group(5) is not None else 59
        tz_hours = 0 if "utc" in low else (9 if "kst" in low else 8)
        try:
            tz = datetime.timezone(datetime.timedelta(hours=tz_hours))
            return int(datetime.datetime(y, mo, d, hh, mm, 59, tzinfo=tz).timestamp())
        except ValueError:
            pass

    # 2. ISO 日期：2027-01-31
    m_iso = re.search(r"(202\d)[-/](\d{1,2})[-/](\d{1,2})(?:\s+(\d{1,2}):(\d{2}))?", text)
    if m_iso:
        y, mo, d = int(m_iso.group(1)), int(m_iso.group(2)), int(m_iso.group(3))
        hh = int(m_iso.group(4)) if m_iso.group(4) else 14
        mm = int(m_iso.group(5)) if m_iso.group(5) else 59
        try:
            return int(datetime.datetime(y, mo, d, hh, mm, 59, tzinfo=datetime.timezone.utc).timestamp())
        except ValueError:
            pass

    # 3. 英文月份：Jan 31, 2027 / 31 Jan 2027
    m_en1 = re.search(
        r"\b(Jan(?:uary)?|Feb(?:ruary)?|Mar(?:ch)?|Apr(?:il)?|May|Jun(?:e)?|Jul(?:y)?|Aug(?:ust)?|Sep(?:t(?:ember)?)?|Oct(?:ober)?|Nov(?:ember)?|Dec(?:ember)?)\s+(\d{1,2}),?\s+(202\d)(?:[,\s]+(\d{1,2}):(\d{2}))?",
        text,
        re.I,
    )
    if m_en1:
        mo = MONTH_MAP[m_en1.group(1).lower()]
        d, y = int(m_en1.group(2)), int(m_en1.group(3))
        hh = int(m_en1.group(4)) if m_en1.group(4) else 14
        mm = int(m_en1.group(5)) if m_en1.group(5) else 59
        try:
            return int(datetime.datetime(y, mo, d, hh, mm, 59, tzinfo=datetime.timezone.utc).timestamp())
        except ValueError:
            pass

    m_en2 = re.search(
        r"\b(\d{1,2})\s+(Jan(?:uary)?|Feb(?:ruary)?|Mar(?:ch)?|Apr(?:il)?|May|Jun(?:e)?|Jul(?:y)?|Aug(?:ust)?|Sep(?:t(?:ember)?)?|Oct(?:ober)?|Nov(?:ember)?|Dec(?:ember)?)\s+(202\d)(?:[,\s]+(\d{1,2}):(\d{2}))?",
        text,
        re.I,
    )
    if m_en2:
        d = int(m_en2.group(1))
        mo = MONTH_MAP[m_en2.group(2).lower()]
        y = int(m_en2.group(3))
        hh = int(m_en2.group(4)) if m_en2.group(4) else 14
        mm = int(m_en2.group(5)) if m_en2.group(5) else 59
        try:
            return int(datetime.datetime(y, mo, d, hh, mm, 59, tzinfo=datetime.timezone.utc).timestamp())
        except ValueError:
            pass

    return 0


# ---------------------------------------------------------------------------
# 各源解析器（纯函数与网络获取解耦，便于离线单元测试）
# ---------------------------------------------------------------------------

def parse_official_notice_detail(subject: str, html_or_text: str, locale: str = "zh-cn") -> list[dict[str, Any]]:
    """从单篇官网公告正文中提取兑换码、奖励与截止时间。"""
    txt = BeautifulSoup(html_or_text or "", "html.parser").get_text("\n")
    full = f"{subject or ''}\n{txt}"
    low = full.lower()
    if not any(k in low for k in ("优惠券", "優惠券", "兑换码", "兌換碼", "coupon", "クーポン")):
        return []

    explicit_re = re.compile(
        r"(?:优惠券代码|優惠券代碼|优惠码|兑换码|兌換碼|Coupon\s*Code|쿠폰\s*코드|クーポンコード)\s*[:：\-–—]\s*([A-Z0-9]{6,24})",
        re.I,
    )
    reward_zh_re = re.compile(r"(?:礼物内容|獎勵內容|奖励内容|优惠券奖励)\s*[:：\-–—]\s*([^\n]+)")
    reward_en_re = re.compile(r"(?:Reward|Gift|Contents?)\s*[:：\-–—]\s*([^\n]+)", re.I)

    codes: list[str] = []
    for m in explicit_re.findall(full):
        c = m.strip().upper()
        if is_valid_coupon_code(c) and c not in codes:
            codes.append(c)

    if not codes:
        for m in re.findall(r"\b(202[5-9]BD2[A-Z0-9]{2,8}|[2-9]\d0[1-9]BD2[A-Z0-9]{2,8}|202[6-9]HNY[A-Z0-9]{3,12})\b", full):
            c = m.strip().upper()
            if is_valid_coupon_code(c) and c not in codes:
                codes.append(c)

    if not codes:
        return []

    reward_zh = ""
    reward_en = ""
    if locale.startswith("zh"):
        m_rz = reward_zh_re.search(full)
        if m_rz:
            reward_zh = m_rz.group(1).strip()
    elif locale.startswith("en"):
        m_re = reward_en_re.search(full)
        if m_re:
            reward_en = m_re.group(1).strip()
            reward_zh = translate_en_reward_to_zh(reward_en)

    # 提取有效期行
    end_at = 0
    lines = [ln.strip() for ln in full.splitlines() if ln.strip()]
    for i, ln in enumerate(lines):
        if any(k in ln.lower() for k in ("兑换时间", "兑换有效期", "领取时间", "有效期间", "claim period", "validity", "redemption period", "期間")):
            window_text = " ".join(lines[i:min(len(lines), i + 3)])
            # 若存在波浪号 ~ / ～，优先解析结束端日期（若结束端缺年份则补起始端年份）
            if "~" in window_text or "～" in window_text:
                parts = re.split(r"[~～]", window_text, maxsplit=1)
                start_year_m = re.search(r"(202\d)", parts[0])
                end_part = parts[1]
                if start_year_m and not re.search(r"202\d", end_part):
                    end_part = f"{start_year_m.group(1)}年" + end_part.lstrip()
                end_at = parse_iso_or_en_expiry(end_part)
            if end_at <= 0:
                end_at = parse_iso_or_en_expiry(window_text)
            if end_at > 0:
                break

    return [
        {
            "code": c,
            "reward": reward_zh,
            "rewardEn": reward_en,
            "endAt": end_at,
            "source": "official",
        }
        for c in codes
    ]


def parse_gamewith_html(html_text: str, ref_utc: datetime.datetime | None = None) -> list[dict[str, Any]]:
    """解析日本 GameWith 兑换码专页中的「使用可能なクーポンコード」区块。"""
    ref = ref_utc or datetime.datetime.now(datetime.timezone.utc)
    active_part = html_text.split("期限切れのクーポン")[0] if "期限切れのクーポン" in html_text else html_text
    text = BeautifulSoup(active_part, "html.parser").get_text("\n")
    if "使用可能なクーポンコード" in text:
        text = text.split("使用可能なクーポンコード", 1)[1]
    for stop_kw in ("使えるクーポンは公式Discord", "クーポンコードの入力方法", "クーポンコードの注意点"):
        if stop_kw in text:
            text = text.split(stop_kw, 1)[0]

    lines = [ln.strip() for ln in text.splitlines() if ln.strip()]
    results: list[dict[str, Any]] = []
    seen: set[str] = set()
    i = 0
    while i < len(lines):
        ln = lines[i]
        c = ln.upper()
        if is_valid_coupon_code(c) and c not in seen:
            # GameWith 结构：<CODE> -> 期限 -> <date> -> 報酬 -> <reward lines...>
            exp_lines: list[str] = []
            rew_lines: list[str] = []
            mode = ""
            j = i + 1
            while j < min(len(lines), i + 10):
                cur = lines[j]
                if cur in ("NEW", "受付中") or re.match(r"^\d{1,2}/\d{1,2}\(.\)追加$", cur):
                    break
                if is_valid_coupon_code(cur.upper()) and j > i + 2:
                    break
                if cur == "期限":
                    mode = "exp"
                elif cur == "報酬":
                    mode = "rew"
                elif mode == "exp":
                    exp_lines.append(cur)
                elif mode == "rew":
                    rew_lines.append(cur)
                j += 1
            zh_rew, en_rew = translate_jp_reward(" ".join(rew_lines))
            end_at = parse_jst_month_day_expiry(" ".join(exp_lines), ref)
            seen.add(c)
            results.append({
                "code": c,
                "reward": zh_rew,
                "rewardEn": en_rew,
                "endAt": end_at,
                "source": "gamewith",
            })
            i = j
            continue
        i += 1
    return results


def parse_browndust2meta_html(html_text: str) -> list[dict[str, Any]]:
    active_html = html_text.split("Expired")[0] if "Expired" in html_text else html_text
    soup = BeautifulSoup(active_html, "html.parser")
    results: list[dict[str, Any]] = []
    seen: set[str] = set()
    for code_el in soup.find_all("code"):
        c = code_el.get_text(strip=True).upper()
        if not is_valid_coupon_code(c) or c in seen:
            continue
        card = code_el.parent
        for _ in range(3):
            if card and card.parent and len(card.get_text(" ", strip=True)) < 40:
                card = card.parent
        card_lines = [ln.strip() for ln in (card.get_text("\n") if card else "").splitlines() if ln.strip()]
        reward_en = ""
        end_at = 0
        for idx, ln in enumerate(card_lines):
            if ln.upper() == c or ln.lower() in ("available", "copy") or "redeem on official" in ln.lower():
                continue
            if ln.lower().startswith("until") or re.search(r"\b202\d\b", ln):
                window = " ".join(card_lines[idx:min(len(card_lines), idx + 2)])
                end_at = end_at or parse_iso_or_en_expiry(window)
            elif not reward_en:
                reward_en = ln
        seen.add(c)
        results.append({
            "code": c,
            "reward": translate_en_reward_to_zh(reward_en),
            "rewardEn": reward_en,
            "endAt": end_at,
            "source": "browndust2meta",
        })
    return results


def parse_bd2db_html(html_text: str) -> list[dict[str, Any]]:
    soup = BeautifulSoup(html_text, "html.parser")
    results: list[dict[str, Any]] = []
    seen: set[str] = set()
    for row in soup.select('[data-testid="coupon-row"]'):
        btn = row.select_one('[data-testid="coupon-code"]')
        if not btn:
            continue
        spans = btn.find_all("span")
        if not spans:
            continue
        c = spans[0].get_text(" ", strip=True).split()[0].strip().upper()
        if not is_valid_coupon_code(c) or c in seen:
            continue
        meta = spans[1].get_text(" ", strip=True) if len(spans) > 1 else ""
        parts = [p.strip() for p in re.split(r"[·•]", meta) if p.strip()]
        reward_en = parts[0] if parts else ""
        end_at = parse_iso_or_en_expiry(parts[1]) if len(parts) > 1 else 0
        seen.add(c)
        results.append({
            "code": c,
            "reward": translate_en_reward_to_zh(reward_en),
            "rewardEn": reward_en,
            "endAt": end_at,
            "source": "bd2db",
        })
    return results


def parse_browndust2_wiki_html(html_text: str) -> list[dict[str, Any]]:
    soup = BeautifulSoup(html_text, "html.parser")
    first_table = soup.find("table")
    if not first_table:
        return []
    results: list[dict[str, Any]] = []
    seen: set[str] = set()
    for tr in first_table.find_all("tr")[1:]:
        tds = [td.get_text(" ", strip=True) for td in tr.find_all(["td", "th"])]
        if len(tds) < 3:
            continue
        c = re.sub(r"[^A-Za-z0-9]", "", tds[0]).upper()
        if not is_valid_coupon_code(c) or c in seen:
            continue
        window, notes = tds[1], tds[2]
        end_at = 0
        if "→" in window or "–" in window or "-" in window:
            tail = re.split(r"[→–—]", window)[-1]
            end_at = parse_iso_or_en_expiry(tail)
        if end_at <= 0:
            end_at = parse_iso_or_en_expiry(window)
        seen.add(c)
        results.append({
            "code": c,
            "reward": translate_en_reward_to_zh(notes),
            "rewardEn": notes,
            "endAt": end_at,
            "source": "browndust2wiki",
        })
    return results


def parse_gamekee_json(payload: dict[str, Any]) -> list[dict[str, Any]]:
    rows = payload.get("data") or []
    results: list[dict[str, Any]] = []
    seen: set[str] = set()
    for row in rows:
        c = (row.get("code") or "").strip().upper()
        if not is_valid_coupon_code(c) or c in seen:
            continue
        seen.add(c)
        results.append({
            "code": c,
            "reward": (row.get("content") or "").strip(),
            "rewardEn": "",
            "endAt": int(row.get("end_at") or 0),
            "source": "gamekee",
        })
    return results


# ---------------------------------------------------------------------------
# 网络拉取层
# ---------------------------------------------------------------------------

def fetch_source_official(timeout: float = 12.0) -> list[dict[str, Any]]:
    out: list[dict[str, Any]] = []
    cutoff = (datetime.datetime.now(datetime.timezone.utc) - datetime.timedelta(days=40)).strftime("%Y-%m-%d")
    queries = [
        ("/notices", {"locale": "zh-cn", "page": 0, "limit": 8}),
        ("/notices", {"locale": "en-us", "page": 0, "limit": 6}),
        ("/notices/search", {"q": "优惠券", "locale": "zh-cn", "page": 0, "limit": 5}),
        ("/notices/search", {"q": "Coupon", "locale": "en-us", "page": 0, "limit": 5}),
    ]
    seen_notices: set[tuple[str, Any]] = set()
    for path, params in queries:
        locale = str(params["locale"])
        r = requests.get(
            f"https://webapi.browndust2.com/api{path}",
            params=params,
            headers={"User-Agent": UA_DESKTOP},
            timeout=timeout,
        )
        if r.status_code != 200:
            continue
        for it in r.json().get("items") or []:
            key = (locale, it.get("id"))
            if key in seen_notices:
                continue
            seen_notices.add(key)
            pub = it.get("publishedAt") or ""
            if pub and pub[:10] < cutoff:
                continue
            dr = requests.get(
                f"https://webapi.browndust2.com/api/notices/{it['id']}",
                params={"locale": locale},
                headers={"User-Agent": UA_DESKTOP},
                timeout=timeout,
            )
            if dr.status_code != 200:
                continue
            dj = dr.json()
            out.extend(parse_official_notice_detail(
                str(dj.get("subject") or it.get("subject") or ""),
                str(dj.get("contentHtml") or dj.get("content") or ""),
                locale=locale,
            ))
    return out


def fetch_source_gamewith(timeout: float = 12.0) -> list[dict[str, Any]]:
    r = requests.get("https://gamewith.jp/browndust2/522280", headers={"User-Agent": UA_DESKTOP}, timeout=timeout)
    r.raise_for_status()
    return parse_gamewith_html(r.text)


def fetch_source_browndust2meta(timeout: float = 12.0) -> list[dict[str, Any]]:
    r = requests.get("https://browndust2meta.com/codes", headers={"User-Agent": UA_DESKTOP}, timeout=timeout)
    r.raise_for_status()
    return parse_browndust2meta_html(r.text)


def fetch_source_bd2db(timeout: float = 12.0) -> list[dict[str, Any]]:
    r = requests.get("https://browndust2-db.souseha.com/en", headers={"User-Agent": UA_CRAWLER}, timeout=timeout)
    r.raise_for_status()
    return parse_bd2db_html(r.text)


def fetch_source_browndust2wiki(timeout: float = 12.0) -> list[dict[str, Any]]:
    r = requests.get("https://browndust2.wiki/codes/", headers={"User-Agent": UA_DESKTOP}, timeout=timeout)
    r.raise_for_status()
    return parse_browndust2_wiki_html(r.text)


def fetch_source_gamekee(timeout: float = 12.0) -> list[dict[str, Any]]:
    out: list[dict[str, Any]] = []
    for page_no in (1, 2):
        r = requests.post(
            "https://www.gamekee.com/v1/game/cdk2/queryByServerIdPageList",
            json={"server_id": 12, "page_no": page_no, "limit": 10},
            headers={
                "User-Agent": UA_ANDROID,
                "X-Requested-With": "XMLHttpRequest",
                "game-id": "50118",
                "game-alias": "zsca2",
            },
            timeout=timeout,
        )
        r.raise_for_status()
        out.extend(parse_gamekee_json(r.json()))
    return out


# ---------------------------------------------------------------------------
# 合并、裁剪与稳定序列化
# ---------------------------------------------------------------------------

SOURCE_REWARD_ZH_RANK = {
    "official": 0,
    "gamekee": 1,
    "gamewith": 2,
    "browndust2meta": 3,
    "bd2db": 4,
    "browndust2wiki": 5,
    "cached": 6,
}

SOURCE_REWARD_EN_RANK = {
    "official": 0,
    "browndust2meta": 1,
    "bd2db": 2,
    "gamewith": 3,
    "browndust2wiki": 4,
    "gamekee": 5,
    "cached": 6,
}

SOURCE_EXPIRY_RANK = {
    "official": 0,
    "gamekee": 1,
    "gamewith": 2,
    "browndust2meta": 3,
    "bd2db": 4,
    "browndust2wiki": 5,
    "cached": 6,
}


def merge_coupon_entries(
    raw_entries: list[dict[str, Any]],
    now_ts: int,
    existing_items: list[dict[str, Any]] | None = None,
) -> list[dict[str, Any]]:
    """按 code 归并多源记录，并剔除过期超过 RETENTION_EXPIRED_SECONDS 的历史码。"""
    grouped: dict[str, list[dict[str, Any]]] = {}

    for item in (existing_items or []):
        c = (item.get("code") or "").strip().upper()
        if is_valid_coupon_code(c):
            grouped.setdefault(c, []).append({
                "code": c,
                "reward": (item.get("reward") or "").strip(),
                "rewardEn": (item.get("rewardEn") or "").strip(),
                "endAt": int(item.get("endAt") or 0),
                "source": "cached",
                "prevSources": list(item.get("sources") or []),
            })

    for entry in raw_entries:
        c = (entry.get("code") or "").strip().upper()
        if is_valid_coupon_code(c):
            grouped.setdefault(c, []).append(entry)

    merged: list[dict[str, Any]] = []
    min_keep_end = now_ts - RETENTION_EXPIRED_SECONDS

    for code, candidates in grouped.items():
        # 选择最高优先级的非空中文奖励
        zh_cands = [
            (SOURCE_REWARD_ZH_RANK.get(x.get("source", "cached"), 99), x.get("reward", "").strip())
            for x in candidates if (x.get("reward") or "").strip()
        ]
        zh_cands.sort(key=lambda t: t[0])
        reward_zh = zh_cands[0][1] if zh_cands else ""

        # 选择最高优先级的非空英文奖励
        en_cands = [
            (SOURCE_REWARD_EN_RANK.get(x.get("source", "cached"), 99), x.get("rewardEn", "").strip())
            for x in candidates if (x.get("rewardEn") or "").strip()
        ]
        en_cands.sort(key=lambda t: t[0])
        reward_en = en_cands[0][1] if en_cands else ""

        if not reward_zh and reward_en:
            reward_zh = translate_en_reward_to_zh(reward_en) or reward_en

        # 选择最高优先级的非零截止时间
        exp_cands = [
            (SOURCE_EXPIRY_RANK.get(x.get("source", "cached"), 99), int(x.get("endAt") or 0))
            for x in candidates if int(x.get("endAt") or 0) > 0
        ]
        exp_cands.sort(key=lambda t: t[0])
        end_at = exp_cands[0][1] if exp_cands else 0

        if 1 <= end_at < min_keep_end:
            continue

        live_sources = sorted({
            x["source"] for x in candidates
            if x.get("source") and x.get("source") != "cached"
        })
        if not live_sources:
            prev = []
            for x in candidates:
                prev.extend(x.get("prevSources") or [])
            live_sources = sorted(set(prev)) or ["cached"]

        merged.append({
            "code": code,
            "reward": reward_zh,
            "rewardEn": reward_en,
            "endAt": end_at,
            "sources": live_sources,
        })

    def sort_key(it: dict[str, Any]):
        end_at = it["endAt"]
        expired = 1 <= end_at <= now_ts
        exp_order = end_at if (not expired and end_at > 0) else (
            9999999999 if not expired else -end_at
        )
        return (1 if expired else 0, exp_order, it["code"])

    merged.sort(key=sort_key)
    return merged


def collect_all_live_sources(timeout: float = 12.0) -> tuple[list[dict[str, Any]], dict[str, str]]:
    fetchers = {
        "official": fetch_source_official,
        "gamewith": fetch_source_gamewith,
        "browndust2meta": fetch_source_browndust2meta,
        "bd2db": fetch_source_bd2db,
        "browndust2wiki": fetch_source_browndust2wiki,
        "gamekee": fetch_source_gamekee,
    }
    entries: list[dict[str, Any]] = []
    statuses: dict[str, str] = {}
    with concurrent.futures.ThreadPoolExecutor(max_workers=len(fetchers)) as pool:
        future_map = {pool.submit(fn, timeout): name for name, fn in fetchers.items()}
        for fut in concurrent.futures.as_completed(future_map):
            name = future_map[fut]
            try:
                res = fut.result()
                entries.extend(res)
                statuses[name] = f"ok ({len(res)})"
            except Exception as exc:
                statuses[name] = f"error: {exc}"
    return entries, statuses


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description="Aggregate Brown Dust 2 coupon codes from public sources.")
    ap.add_argument("--output", required=True, help="Output JSON path")
    ap.add_argument("--merge-existing", default=None, help="Optional existing coupons.json to merge with")
    ap.add_argument("--timeout", type=float, default=15.0)
    args = ap.parse_args(argv)

    now_ts = int(time.time())
    prev_doc: dict[str, Any] = {}
    if args.merge_existing and os.path.isfile(args.merge_existing):
        try:
            with open(args.merge_existing, "r", encoding="utf-8") as fh:
                prev_doc = json.load(fh)
        except Exception as exc:
            print(f"WARN: failed to read existing {args.merge_existing}: {exc}", file=sys.stderr)

    raw_entries, statuses = collect_all_live_sources(timeout=args.timeout)
    for k, v in sorted(statuses.items()):
        print(f"  [{k:15s}] {v}")

    if not raw_entries and not prev_doc.get("items"):
        print("ERROR: all coupon sources returned 0 items and no existing cache available", file=sys.stderr)
        return 1

    merged_items = merge_coupon_entries(raw_entries, now_ts=now_ts, existing_items=prev_doc.get("items"))

    # 若实质内容完全没变，保持上次 updatedAt 以避免无意义 Git 空改提交
    if prev_doc.get("schemaVersion") == SCHEMA_VERSION and prev_doc.get("items") == merged_items:
        updated_at = int(prev_doc.get("updatedAt") or now_ts)
        changed = False
    else:
        updated_at = now_ts
        changed = True

    doc = {
        "schemaVersion": SCHEMA_VERSION,
        "updatedAt": updated_at,
        "items": merged_items,
    }
    os.makedirs(os.path.dirname(os.path.abspath(args.output)), exist_ok=True)
    tmp_path = args.output + ".tmp"
    with open(tmp_path, "w", encoding="utf-8", newline="\n") as fh:
        json.dump(doc, fh, ensure_ascii=False, indent=2)
        fh.write("\n")
    os.replace(tmp_path, args.output)
    print(f"Wrote {len(merged_items)} coupon(s) to {args.output} (changed={changed})")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
