# -*- coding: utf-8 -*-
import datetime
import unittest

from tools import aggregate_coupons as agg


class AggregateCouponsTest(unittest.TestCase):

    def test_parses_official_new_year_notice_code_reward_and_expiry(self):
        subject = "📢 《棕色尘埃2》 2027年元旦寄语"
        html = """
        <div>
          <p>🎁 元旦特别纪念礼物</p>
          <p>- 兑换码：2027HNYMASTER</p>
          <p>- 礼物内容：抽抽乐券×10</p>
          <p>- 兑换时间：2027年1月1日（五）～1月4日（一）22:59</p>
        </div>
        """
        items = agg.parse_official_notice_detail(subject, html, locale="zh-cn")
        self.assertEqual(1, len(items))
        self.assertEqual("2027HNYMASTER", items[0]["code"])
        self.assertEqual("抽抽乐券×10", items[0]["reward"])
        # 2027-01-04 22:59:59 UTC+8 == 2027-01-04 14:59:59 UTC
        expected_ts = int(datetime.datetime(2027, 1, 4, 14, 59, 59, tzinfo=datetime.timezone.utc).timestamp())
        self.assertEqual(expected_ts, items[0]["endAt"])

    def test_parses_gamewith_japanese_active_section_and_translates_rewards(self):
        sample_html = """
        <h2>使用可能なクーポンコード</h2>
        <div>
          <p>NEW</p><p>1/1(金)追加</p><p>受付中</p>
          <p>2701BD2TYR</p>
          <p>期限</p><p>1/31(日) 23:59まで</p>
          <p>報酬</p><p>1回ガチャ券x3</p>
          <p>9/23(水)追加</p><p>受付中</p>
          <p>COFFEEWITHMASTER</p>
          <p>期限</p><p>不明</p>
          <p>報酬</p><p>ダイヤx600</p><p>コーヒーとチュロス(アバターアイテム)</p>
        </div>
        <h2>期限切れのクーポンコード</h2>
        <div><p>OLDEXPIRED25</p></div>
        """
        ref = datetime.datetime(2027, 1, 1, 2, 0, tzinfo=datetime.timezone.utc)
        items = agg.parse_gamewith_html(sample_html, ref_utc=ref)
        by_code = {x["code"]: x for x in items}
        self.assertIn("2701BD2TYR", by_code)
        self.assertNotIn("OLDEXPIRED25", by_code)
        self.assertEqual("抽抽乐券 ×3", by_code["2701BD2TYR"]["reward"])
        self.assertEqual("3 Draw Tickets", by_code["2701BD2TYR"]["rewardEn"])
        self.assertGreater(by_code["2701BD2TYR"]["endAt"], int(ref.timestamp()))
        self.assertEqual(0, by_code["COFFEEWITHMASTER"]["endAt"])
        self.assertIn("钻石 ×600", by_code["COFFEEWITHMASTER"]["reward"])

    def test_merges_multi_source_duplicates_and_prunes_stale_expired_codes(self):
        now_ts = 1_800_000_000
        raw = [
            {"code": "bd2radiowolf", "reward": "", "rewardEn": "3 Draw Tickets", "endAt": now_ts + 3600, "source": "browndust2meta"},
            {"code": "BD2RADIOWOLF", "reward": "抽抽乐券 ×3", "rewardEn": "", "endAt": now_ts + 7200, "source": "gamewith"},
            {"code": "VERYOLDCODE", "reward": "3抽", "rewardEn": "", "endAt": now_ts - 40 * 86400, "source": "gamekee"},
        ]
        existing = [
            {"code": "STILLVALIDCACHE", "reward": "5星招募券 ×1", "rewardEn": "5★ Recruit Scroll ×1", "endAt": 0, "sources": ["gamekee"]},
        ]
        merged = agg.merge_coupon_entries(raw, now_ts=now_ts, existing_items=existing)
        codes = [x["code"] for x in merged]
        self.assertEqual(["BD2RADIOWOLF", "STILLVALIDCACHE"], codes)
        wolf = merged[0]
        self.assertEqual("抽抽乐券 ×3", wolf["reward"])
        self.assertEqual("3 Draw Tickets", wolf["rewardEn"])
        self.assertEqual(["browndust2meta", "gamewith"], wolf["sources"])


if __name__ == "__main__":
    unittest.main()
