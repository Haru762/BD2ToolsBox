# -*- coding: utf-8 -*-
"""resolver 的跨包误伤防护（真机回归）。

两个真机 INVALID 案例（0.2.14 全量索引下）：
  1. 前缀桥接误伤：立绘 mod 的 char020801_2.png 本地索引不存在（游戏里该分页
     只有 cutscene 版），桥接候选命中过场包 → 整个 mod 被一个贴图分页拖成
     INVALID。mod 其余文件都能落到公共包，正确结果是 KNOWN + 该文件 unresolved。
  2. 多包歧义：specialillust65.png 命中 4 个包，本地索引消歧挑了贴图集包
     而不是「与兄弟文件同在」的 UI prefab 包 → 整包 INVALID。正确结果 KNOWN。

原则：少数文件指向别的包时不能绑架整个 mod——装包以主文件（skel/atlas/
prefab 骨架类）为准，贴图分页缺失或歧义就让它 unresolved。
"""
import os
import sys
import unittest
from unittest import mock

sys.path.insert(0, os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "python"))

import resolver
import catalog_indexer


class PrefixBridgeCrossBundleTest(unittest.TestCase):
    """案例 1：桥接候选把贴图分页指向过场包，不得拖垮整包。"""

    def test_bridged_texture_page_not_drags_whole_mod_invalid(self):
        # 布局还原自真机：char020801 立绘主文件在包 A；_back 分页在过场包 C；
        # char020801_2.png 游戏里只有 cutscene_ 版（包 C），mod 自带 _2.png
        local = {
            "assetToBundles": {
                "char020801.png": ["A"],
                "char020801.atlas": ["A"],
                "char020801.skel": ["A"],
                "char020801_back1.png": ["C"],
            },
            # catalog 兜底表里有 cutscene_char020801_2.png（过场包）
            "catalogAssetToBundle": {
                "cutscene_char020801_2.png": ["C"],
            },
        }
        files = ["char020801.png", "char020801.atlas", "char020801.skel",
                 "char020801_back1.png", "char020801_2.png"]
        r = resolver.resolve_mod_folder(files, local)
        self.assertEqual("KNOWN", r["resolutionState"],
                         "贴图分页被桥接到过场包不该拖垮立绘 mod: %s" % r["errorReason"])
        self.assertEqual("A", r["targetHash"])
        self.assertIn("char020801_2.png", r["unresolvedFiles"])

    def test_bridge_still_saves_cutscene_mod_when_it_is_the_mod(self):
        """对照：整包都是无前缀的过场 mod（0.2.12 修的场景）必须仍能被救。"""
        local = {
            "assetToBundles": {},   # 本地没扫到 → catalog 兜底
            "catalogAssetToBundle": {
                "cutscene_char066401.atlas": ["CUT"],
                "cutscene_char066401.skel": ["CUT"],
                "cutscene_char066401.png": ["CUT"],
            },
        }
        files = ["char066401.atlas", "char066401.skel", "char066401.png"]
        r = resolver.resolve_mod_folder(files, local)
        self.assertEqual("KNOWN", r["resolutionState"])
        self.assertEqual("CUT", r["targetHash"])

    def test_direct_name_wins_when_only_prefix_bridge_competes(self):
        local = {
            "assetToBundles": {
                "charx.png": ["z-direct"],
                "cutscene_charx.png": ["a-bridged"],
            },
        }
        result = resolver.resolve_mod_folder(["charx.png"], local)
        self.assertEqual("z-direct", result["targetHash"])

    def test_catalog_direct_idle_bundle_wins_over_local_cutscene_bridge(self):
        """真机回归（char067804 立绘 Mod 误装进技能动画包）：
        本地部分扫描索引只扫到了技能包 cutscene_char067804，未扫到立绘包 char067804；
        catalog 补表里有精确同名 char067804 → 立绘包。必须命中立绘包，绝不能被本地
        表的 cutscene_ 猜测截胡错配进技能动画包。
        """
        local = {
            "assetToBundles": {
                "cutscene_char067804.atlas": ["d6cfba984c838b488c9390f82f20d9b7"],
                "cutscene_char067804.png": ["d6cfba984c838b488c9390f82f20d9b7"],
                "cutscene_char067804.skel": ["d6cfba984c838b488c9390f82f20d9b7"],
            },
            "catalogAssetToBundle": {
                "char067804.atlas": ["998d1fcf2bcead4b8d50cd36b8e5bad0"],
                "char067804.png": ["998d1fcf2bcead4b8d50cd36b8e5bad0"],
                "char067804.skel": ["998d1fcf2bcead4b8d50cd36b8e5bad0"],
                "cutscene_char067804.atlas": ["d6cfba984c838b488c9390f82f20d9b7"],
                "cutscene_char067804.png": ["d6cfba984c838b488c9390f82f20d9b7"],
                "cutscene_char067804.skel": ["d6cfba984c838b488c9390f82f20d9b7"],
            },
        }
        files = ["char067804.atlas", "char067804.png", "char067804.skel"]
        result = resolver.resolve_mod_folder(files, local)
        self.assertEqual("KNOWN", result["resolutionState"])
        self.assertEqual("998d1fcf2bcead4b8d50cd36b8e5bad0", result["targetHash"])
        self.assertEqual(
            {"char067804.atlas", "char067804.png", "char067804.skel"},
            {t["resolvedAssetKey"] for t in result["resolvedTargets"]},
        )


class MultiBundleDisambiguationTest(unittest.TestCase):
    """案例 2：同名资产多包，优先「与兄弟文件同在」的包。"""

    def test_multi_hit_prefers_bundle_shared_with_siblings(self):
        # 还原自真机：specialillust65 的 atlas/skel(_2/_3 分页) 在包 A，
        # specialillust65.png 同名落在 A/B/...4 个包里
        local = {
            "assetToBundles": {
                "specialillust65.atlas": ["A"],
                "specialillust65.skel": ["A"],
                "specialillust65_2.png": ["A"],
                "specialillust65_3.png": ["A"],
                # png 命中 4 个包（A、B1、B2、B3）
                "specialillust65.png": ["A", "B1", "B2", "B3"],
            },
            "catalogAssetToBundle": {},
        }
        files = ["specialillust65.atlas", "specialillust65.skel",
                 "specialillust65.png", "specialillust65_2.png",
                 "specialillust65_3.png"]
        r = resolver.resolve_mod_folder(files, local)
        self.assertEqual("KNOWN", r["resolutionState"],
                         "同名多包应收窄到与兄弟文件同在的包: %s" % r["errorReason"])
        self.assertEqual("A", r["targetHash"])


    def test_true_multi_bundle_mod_still_invalid(self):
        """对照：主文件（skel/atlas）真的分家时仍须 INVALID，不许放宽。"""
        local = {
            "assetToBundles": {
                "charx.skel": ["P"],
                "charx.atlas": ["Q"],
                "charx.png": ["P", "Q"],
            },
            "catalogAssetToBundle": {},
        }
        r = resolver.resolve_mod_folder(["charx.skel", "charx.atlas", "charx.png"], local)
        self.assertEqual("INVALID", r["resolutionState"])

    def test_complete_pair_does_not_hide_another_matched_skeleton(self):
        local = {
            "assetToBundles": {
                "charx.skel": ["A"],
                "charx.atlas": ["A"],
                "chary.skel.bytes": ["B"],
            },
        }
        result = resolver.resolve_mod_folder(["charx.skel", "charx.atlas", "chary.skel.bytes"], local)
        self.assertEqual("INVALID", result["resolutionState"])

    def test_complete_pair_beats_incompatible_single_file_catalog_picks(self):
        local = {
            "assetToBundles": {
                "charx.skel": ["idle", "complete"],
                "charx.atlas": ["other", "complete"],
                "charx.png": ["other", "idle"],
                "metadata.json": ["other"],
            },
            "catalogAssetToBundle": {
                "charx.skel.bytes": "idle",
                "charx.atlas.txt": ["other"],
            },
        }
        result = resolver.resolve_mod_folder(
            ["CharX.skel.bytes", "CharX.atlas.txt", "CharX.png", "metadata.json"], local)
        self.assertEqual("complete", result["targetHash"])
        self.assertEqual(["CharX.png", "metadata.json"], result["unresolvedFiles"])
        self.assertEqual({"charx.skel", "charx.atlas"},
                         {item["resolvedAssetKey"] for item in result["resolvedTargets"]})

    def test_catalog_can_break_tie_between_two_complete_pairs(self):
        local = {
            "assetToBundles": {
                "charx.skel.bytes": ["A", "B"],
                "charx.atlas.txt": ["A", "B"],
            },
            "catalogAssetToBundle": {"charx.atlas": "B"},
        }
        result = resolver.resolve_mod_folder(["charx.json", "charx.atlas"], local)
        self.assertEqual("B", result["targetHash"])
        self.assertEqual("CATALOG_FILTERED", result["resolvedTargets"][1]["matchStrategy"])


class LocalPackTitleCatalogFanoutTest(unittest.TestCase):
    def test_language_catalog_entries_index_to_one_wallpaper_and_resolve(self):
        bundle_names = [
            "32299504ae004449fef2559a11f47d12",
            "37800ef6dc4a49f7c19d6bdf7200e560",
            "40094fcd40478cdd642b76a1514375db",
            "b2079afd5dbe2e40c29225144e058b1c",
            "e0dd9a1f0c1be9a8301ee9fddee1c38c",
        ]
        addresses = [
            "LocalPackTitle/localpacktitle5.spriteatlasv2",
            "LocalPackTitle_CN/localpacktitle5_CN.spriteatlasv2",
            "LocalPackTitle_TW/localpacktitle5_TW.spriteatlasv2",
            "LocalPackTitle_JP/localpacktitle5_JP.spriteatlasv2",
            "LocalPackTitle_EN/localpacktitle5_EN.spriteatlasv2",
        ]

        class FakeCatalog:
            def __init__(self, _content):
                self.entries = list(range(len(addresses)))
                self.bundles = {}

            def primary_key_of(self, index):
                return addresses[index]

            def bundle_of(self, index):
                return {"bundle_name": bundle_names[index]}

            def internal_id_of(self, _index):
                return None

        with mock.patch.object(catalog_indexer, "Catalog", FakeCatalog):
            index = catalog_indexer.build_catalog_asset_index({}, {"pack5_title1.png"})

        self.assertEqual(bundle_names, index["pack5_title1.png"])
        result = resolver.resolve_mod_folder(
            ["pack5_title1.png"], {"assetToBundles": {}, "catalogAssetToBundle": index}
        )
        self.assertEqual("KNOWN", result["resolutionState"])
        self.assertIn(result["targetHash"], bundle_names)
        self.assertEqual("pack5_title1.png", result["resolvedTargets"][0]["resolvedAssetKey"])

    def test_cutscene_spine_mod_with_extra_textures_subdir_resolves_to_cutscene_bundle(self):
        local = {
            "assetToBundles": {
                "cutscene_char060706.skel": ["bundle_cutscene_rafina"],
                "cutscene_char060706.atlas": ["bundle_cutscene_rafina"],
                "cutscene_char060706.png": ["bundle_cutscene_rafina"],
            },
            "catalogAssetToBundle": {},
        }
        result = resolver.resolve_mod_folder(
            [
                "cutscene_char060706.atlas",
                "cutscene_char060706.json",
                "cutscene_char060706.png",
                "textures/char060706_back1 new.png",
            ],
            local,
        )
        self.assertEqual("KNOWN", result["resolutionState"])
        self.assertEqual("bundle_cutscene_rafina", result["targetHash"])
        self.assertEqual(["char060706_back1 new.png"], result["unresolvedFiles"])


if __name__ == "__main__":
    unittest.main()
