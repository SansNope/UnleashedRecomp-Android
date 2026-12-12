package org.libsdl.app;

/**
 * The stage record keys of the save data, 380 rows: the numeric key, the stage id that is
 * entered under the key ("a|b" = both, "" = none found), the kind, and the number of Sun and
 * Moon Medals counted for the key (200 and 200 in all). Numbers and stage ids only: no display
 * names are shipped. A row's label is built from its stage id and kind by label(). No Android
 * imports.
 */
final class StageTable {
    static final int KIND_DAY_ACT = 0;
    static final int KIND_NIGHT_ACT = 1;
    static final int KIND_BOSS = 2;
    static final int KIND_EXTRA = 3;
    static final int KIND_ENTRANCE = 4;
    static final int KIND_TOWN = 5;
    static final int KIND_LAB = 6;
    static final int KIND_MISSION = 7;
    static final int KIND_TRIAL = 8;
    static final int COUNT = 380, SUN_TOTAL = 200, MOON_TOTAL = 200;

    private StageTable() {}

    static final int[] KEY = {
        60090, 60040, 60041, 60042, 60043, 60044, 60045, 60046, 60047, 60700, 60710, 60720,
        60050, 60056, 60057, 60060, 60066, 60067, 60020, 60010, 61040, 61041, 61042, 61043,
        61044, 61045, 61046, 61047, 61730, 61740, 61750, 61760, 61050, 61056, 61057, 61010,
        50040, 50041, 50042, 50043, 50044, 50045, 50046, 50047, 50710, 50730, 50740, 50810,
        50080, 50086, 50087, 50050, 50056, 50057, 50060, 50066, 50067, 50070, 50076, 50077,
        50110, 50116, 50117, 50020, 50010, 50030, 50100, 50106, 50107, 51040, 51041, 51042,
        51043, 51044, 51045, 51046, 51047, 51700, 51720, 51760, 51770, 51780, 51790, 51800,
        51050, 51056, 51057, 51010, 10040, 10041, 10042, 10043, 10044, 10045, 10046, 10047,
        10700, 10720, 10730, 10740, 10080, 10086, 10087, 10050, 10056, 10057, 10060, 10066,
        10067, 10070, 10076, 10077, 10020, 10010, 11040, 11041, 11042, 11043, 11044, 11045,
        11046, 11047, 11710, 11750, 11760, 11770, 11050, 11056, 11057, 11060, 11066, 11067,
        11070, 11076, 11077, 11010, 30040, 30041, 30042, 30043, 30044, 30045, 30046, 30047,
        30710, 30720, 30740, 30760, 30790, 30810, 30830, 30050, 30056, 30057, 30060, 30066,
        30067, 30070, 30076, 30077, 30110, 30116, 30117, 30020, 30010, 31040, 31041, 31042,
        31043, 31044, 31045, 31046, 31047, 31700, 31730, 31750, 31770, 31780, 31800, 31080,
        31086, 31087, 31050, 31056, 31057, 31060, 31066, 31067, 31010, 90040, 90041, 90042,
        90043, 90044, 90045, 90046, 90047, 90700, 90710, 90720, 90730, 90740, 90770, 90050,
        90056, 90057, 90060, 90066, 90067, 90070, 90076, 90077, 90020, 90010, 91040, 91041,
        91042, 91043, 91044, 91045, 91046, 91047, 91750, 91780, 91800, 91080, 91086, 91087,
        91050, 91056, 91057, 91060, 91066, 91067, 91010, 80040, 80041, 80042, 80043, 80044,
        80045, 80046, 80047, 80700, 80710, 80730, 80720, 80780, 80740, 80050, 80056, 80057,
        80060, 80066, 80067, 80070, 80076, 80077, 80020, 80010, 81040, 81041, 81042, 81043,
        81044, 81045, 81046, 81047, 81750, 81760, 81790, 81080, 81086, 81087, 81050, 81056,
        81057, 81060, 81066, 81067, 81010, 20040, 20041, 20042, 20043, 20044, 20045, 20046,
        20047, 20730, 20750, 20080, 20086, 20087, 20050, 20056, 20057, 20060, 20066, 20067,
        20070, 20076, 20077, 20110, 20116, 20117, 20020, 20010, 21040, 21041, 21042, 21043,
        21044, 21045, 21046, 21047, 21700, 21710, 21724, 21760, 21050, 21056, 21057, 21010,
        70040, 70041, 70042, 70043, 70044, 70045, 70046, 70047, 70730, 70740, 70760, 70790,
        70050, 70056, 70057, 70060, 70066, 70067, 70020, 70010, 71040, 71041, 71042, 71043,
        71044, 71045, 71046, 71047, 71700, 71710, 71720, 71750, 71770, 71780, 71050, 71056,
        71057, 71010, 40040, 40041, 40042, 40043, 40044, 40045, 40046, 40047, 40080, 40086,
        40087, 40140, 40146, 40147, 40100, 40106, 40107, 41040,
    };

    static final String[] STAGE_ID = {
        "ActD_MykonosAct1", "ActD_MykonosAct2", "ActD_MykonosAct2",
        "ActD_MykonosAct2", "ActD_MykonosAct2", "ActD_MykonosAct2",
        "ActD_MykonosAct2", "ActD_MykonosAct2", "ActD_MykonosAct2",
        "ActD_Mission_Mykonos", "ActD_Mission_Mykonos", "ActD_Mission_Mykonos",
        "ActD_SubMykonos_01", "ActD_SubMykonos_01", "ActD_SubMykonos_01",
        "ActD_SubMykonos_02", "ActD_SubMykonos_02", "ActD_SubMykonos_02",
        "Town_MykonosETF|Town_MykonosETF_Night", "Town_Mykonos", "ActN_MykonosEvil",
        "ActN_MykonosEvil", "ActN_MykonosEvil", "ActN_MykonosEvil",
        "ActN_MykonosEvil", "ActN_MykonosEvil", "ActN_MykonosEvil",
        "ActN_MykonosEvil", "ActN_Mission_Mykonos", "ActN_Mission_Mykonos",
        "ActN_Mission_Mykonos", "ActN_MykonosEvil", "ActN_SubMykonos_01",
        "ActN_SubMykonos_01", "ActN_SubMykonos_01", "Town_Mykonos_Night",
        "ActD_EU", "ActD_EU", "ActD_EU",
        "ActD_EU", "ActD_EU", "ActD_EU",
        "ActD_EU", "ActD_EU", "ActD_Mission_EU",
        "ActD_Mission_EU", "ActD_Mission_EU", "ActD_Mission_EU",
        "BossEggRayBird", "BossEggRayBird", "BossEggRayBird",
        "ActD_SubEU_01", "ActD_SubEU_01", "ActD_SubEU_01",
        "ActD_SubEU_02", "ActD_SubEU_02", "ActD_SubEU_02",
        "ActD_SubEU_03", "ActD_SubEU_03", "ActD_SubEU_03",
        "ActD_SubEU_04", "ActD_SubEU_04", "ActD_SubEU_04",
        "Town_EuropeanCityETF|Town_EuropeanCityETF_Night", "Town_EuropeanCity", "Town_EULabo|Town_EULabo_Night",
        "ExStageTails1", "ExStageTails1", "ExStageTails1",
        "ActN_EUEvil", "ActN_EUEvil", "ActN_EUEvil",
        "ActN_EUEvil", "ActN_EUEvil", "ActN_EUEvil",
        "ActN_EUEvil", "ActN_EUEvil", "ActN_MissionEU_01",
        "ActN_MissionEU_02", "ActN_EUEvil", "ActN_MissionEU_03",
        "ActN_EUEvil", "ActN_EUEvil", "ActN_EUEvil",
        "ActN_SubEU_01", "ActN_SubEU_01", "ActN_SubEU_01",
        "Town_EuropeanCity_Night", "ActD_Africa", "ActD_Africa",
        "ActD_Africa", "ActD_Africa", "ActD_Africa",
        "ActD_Africa", "ActD_Africa", "ActD_Africa",
        "ActD_Mission_Africa", "ActD_Mission_Africa", "ActD_Mission_Africa",
        "ActD_Mission_Africa", "BossEggBeetle", "BossEggBeetle",
        "BossEggBeetle", "ActD_SubAfrica_01", "ActD_SubAfrica_01",
        "ActD_SubAfrica_01", "ActD_SubAfrica_02", "ActD_SubAfrica_02",
        "ActD_SubAfrica_02", "ActD_SubAfrica_03", "ActD_SubAfrica_03",
        "ActD_SubAfrica_03", "Town_AfricaETF|Town_AfricaETF_Night", "Town_Africa",
        "ActN_AfricaEvil", "ActN_AfricaEvil", "ActN_AfricaEvil",
        "ActN_AfricaEvil", "ActN_AfricaEvil", "ActN_AfricaEvil",
        "ActN_AfricaEvil", "ActN_AfricaEvil", "ActN_Mission_Africa",
        "ActN_Mission_Africa", "ActN_Mission_Africa", "ActN_Mission_Africa",
        "ActN_SubAfrica_01", "ActN_SubAfrica_01", "ActN_SubAfrica_01",
        "ActN_SubAfrica_02", "ActN_SubAfrica_02", "ActN_SubAfrica_02",
        "ActN_SubAfrica_03", "ActN_SubAfrica_03", "ActN_SubAfrica_03",
        "Town_Africa_Night", "ActD_China", "ActD_China",
        "ActD_China", "ActD_China", "ActD_China",
        "ActD_China", "ActD_China", "ActD_China",
        "ActD_Mission_China", "ActD_Mission_China", "ActD_China",
        "ActD_Mission_China", "ActD_Mission_China", "ActD_Mission_China",
        "ActD_China", "ActD_SubChina_01", "ActD_SubChina_01",
        "ActD_SubChina_01", "ActD_SubChina_02", "ActD_SubChina_02",
        "ActD_SubChina_02", "ActD_SubChina_03", "ActD_SubChina_03",
        "ActD_SubChina_03", "ActD_SubChina_04", "ActD_SubChina_04",
        "ActD_SubChina_04", "Town_ChinaETF|Town_ChinaETF_Night", "Town_China",
        "ActN_ChinaEvil", "ActN_ChinaEvil", "ActN_ChinaEvil",
        "ActN_ChinaEvil", "ActN_ChinaEvil", "ActN_ChinaEvil",
        "ActN_ChinaEvil", "ActN_ChinaEvil", "ActN_ChinaEvil",
        "ActN_Mission_China", "ActN_ChinaEvil", "ActN_ChinaEvil",
        "ActN_Mission_China", "ActN_ChinaEvil", "BossPhoenix",
        "BossPhoenix", "BossPhoenix", "ActN_SubChina_01",
        "ActN_SubChina_01", "ActN_SubChina_01", "ActN_SubChina_02",
        "ActN_SubChina_02", "ActN_SubChina_02", "Town_China_Night",
        "ActD_Snow", "ActD_Snow", "ActD_Snow",
        "ActD_Snow", "ActD_Snow", "ActD_Snow",
        "ActD_Snow", "ActD_Snow", "ActD_Mission_Snow",
        "ActD_Mission_Snow", "ActD_Mission_Snow", "ActD_Mission_Snow",
        "ActD_Mission_Snow", "ActD_Mission_Snow", "ActD_SubSnow_01",
        "ActD_SubSnow_01", "ActD_SubSnow_01", "ActD_SubSnow_02",
        "ActD_SubSnow_02", "ActD_SubSnow_02", "ActD_SubSnow_03",
        "ActD_SubSnow_03", "ActD_SubSnow_03", "Town_SnowETF|Town_SnowETF_Night",
        "Town_Snow", "ActN_SnowEvil", "ActN_SnowEvil",
        "ActN_SnowEvil", "ActN_SnowEvil", "ActN_SnowEvil",
        "ActN_SnowEvil", "ActN_SnowEvil", "ActN_SnowEvil",
        "ActN_Mission_Snow", "ActN_Mission_Snow", "ActN_Mission_Snow",
        "BossDarkGaiaMoray", "BossDarkGaiaMoray", "BossDarkGaiaMoray",
        "ActN_SubSnow_01", "ActN_SubSnow_01", "ActN_SubSnow_01",
        "ActN_SubSnow_02", "ActN_SubSnow_02", "ActN_SubSnow_02",
        "Town_Snow_Night", "ActD_Petra", "ActD_Petra",
        "ActD_Petra", "ActD_Petra", "ActD_Petra",
        "ActD_Petra", "ActD_Petra", "ActD_Petra",
        "ActD_Mission_Petra", "ActD_Mission_Petra", "ActD_Mission_Petra",
        "ActD_Mission_Petra", "ActD_Mission_Petra", "ActD_Mission_Petra",
        "ActD_SubPetra_01", "ActD_SubPetra_01", "ActD_SubPetra_01",
        "ActD_SubPetra_02", "ActD_SubPetra_02", "ActD_SubPetra_02",
        "ActD_SubPetra_03", "ActD_SubPetra_03", "ActD_SubPetra_03",
        "Town_PetraCapitalETF|Town_PetraCapitalETF_Night", "Town_PetraCapital", "ActN_PetraEvil",
        "ActN_PetraEvil", "ActN_PetraEvil", "ActN_PetraEvil",
        "ActN_PetraEvil", "ActN_PetraEvil", "ActN_PetraEvil",
        "ActN_PetraEvil", "ActN_Mission_Petra", "ActN_Mission_Petra",
        "ActN_PetraEvil", "BossPetra", "BossPetra",
        "BossPetra", "ActN_SubPetra_01", "ActN_SubPetra_01",
        "ActN_SubPetra_01", "ActN_SubPetra_02", "ActN_SubPetra_02",
        "ActN_SubPetra_02", "Town_PetraCapital_Night", "ActD_Beach",
        "ActD_Beach", "ActD_Beach", "ActD_Beach",
        "ActD_Beach", "ActD_Beach", "ActD_Beach",
        "ActD_Beach", "ActD_Mission_Beach", "ActD_Beach",
        "BossEggLancer", "BossEggLancer", "BossEggLancer",
        "ActD_SubBeach_01", "ActD_SubBeach_01", "ActD_SubBeach_01",
        "ActD_SubBeach_02", "ActD_SubBeach_02", "ActD_SubBeach_02",
        "ActD_SubBeach_03", "ActD_SubBeach_03", "ActD_SubBeach_03",
        "ActD_SubBeach_04", "ActD_SubBeach_04", "ActD_SubBeach_04",
        "Town_SouthEastAsiaETF|Town_SouthEastAsiaETF_Night", "Town_SouthEastAsia", "ActN_BeachEvil",
        "ActN_BeachEvil", "ActN_BeachEvil", "ActN_BeachEvil",
        "ActN_BeachEvil", "ActN_BeachEvil", "ActN_BeachEvil",
        "ActN_BeachEvil", "ActN_BeachEvil", "ActN_BeachEvil",
        "ActN_BeachEvil", "ActN_Mission_Beach", "ActN_SubBeach_01",
        "ActN_SubBeach_01", "ActN_SubBeach_01", "Town_SouthEastAsia_Night",
        "ActD_NY", "ActD_NY", "ActD_NY",
        "ActD_NY", "ActD_NY", "ActD_NY",
        "ActD_NY", "ActD_NY", "ActD_Mission_NY",
        "ActD_Mission_NY", "ActD_NY", "",
        "ActD_SubNY_01", "ActD_SubNY_01", "ActD_SubNY_01",
        "ActD_SubNY_02", "ActD_SubNY_02", "ActD_SubNY_02",
        "Town_NYCityETF|Town_NYCityETF_Night", "Town_NYCity", "ActN_NYEvil",
        "ActN_NYEvil", "ActN_NYEvil", "ActN_NYEvil",
        "ActN_NYEvil", "ActN_NYEvil", "ActN_NYEvil",
        "ActN_NYEvil", "ActN_NYEvil", "ActN_NYEvil",
        "ActN_NYEvil", "ActN_NYEvil", "ActN_NYEvil",
        "ActN_NYEvil", "", "",
        "", "Town_NYCity_Night", "Act_EggmanLand",
        "Act_EggmanLand", "Act_EggmanLand", "Act_EggmanLand",
        "Act_EggmanLand", "Act_EggmanLand", "Act_EggmanLand",
        "Act_EggmanLand", "BossEggDragoon", "BossEggDragoon",
        "BossEggDragoon", "BossDarkGaia1_1Air|BossFinalDarkGaia", "BossDarkGaia1_1Air|BossFinalDarkGaia",
        "BossDarkGaia1_1Air|BossFinalDarkGaia", "ExStageTails2", "ExStageTails2",
        "ExStageTails2", "",
    };

    static final byte[] KIND = {
        0, 0, 8, 8, 8, 8, 8, 8, 8, 7, 7, 7, 0, 8, 8, 0, 8, 8, 4, 5, 1, 8, 8, 8, 8, 8, 8, 8, 7, 7, 7, 7, 1, 8, 8, 5, 0, 8, 8, 8,
        8, 8, 8, 8, 7, 7, 7, 7, 2, 8, 8, 0, 8, 8, 0, 8, 8, 0, 8, 8, 0, 8, 8, 4, 5, 6, 3, 8, 8, 1, 8, 8, 8, 8, 8, 8, 8, 7, 7, 7,
        7, 7, 7, 7, 1, 8, 8, 5, 0, 8, 8, 8, 8, 8, 8, 8, 7, 7, 7, 7, 2, 8, 8, 0, 8, 8, 0, 8, 8, 0, 8, 8, 4, 5, 1, 8, 8, 8, 8, 8,
        8, 8, 7, 7, 7, 7, 1, 8, 8, 1, 8, 8, 1, 8, 8, 5, 0, 8, 8, 8, 8, 8, 8, 8, 7, 7, 7, 7, 7, 7, 7, 0, 8, 8, 0, 8, 8, 0, 8, 8,
        0, 8, 8, 4, 5, 1, 8, 8, 8, 8, 8, 8, 8, 7, 7, 7, 7, 7, 7, 2, 8, 8, 1, 8, 8, 1, 8, 8, 5, 0, 8, 8, 8, 8, 8, 8, 8, 7, 7, 7,
        7, 7, 7, 0, 8, 8, 0, 8, 8, 0, 8, 8, 4, 5, 1, 8, 8, 8, 8, 8, 8, 8, 7, 7, 7, 2, 8, 8, 1, 8, 8, 1, 8, 8, 5, 0, 8, 8, 8, 8,
        8, 8, 8, 7, 7, 7, 7, 7, 7, 0, 8, 8, 0, 8, 8, 0, 8, 8, 4, 5, 1, 8, 8, 8, 8, 8, 8, 8, 7, 7, 7, 2, 8, 8, 1, 8, 8, 1, 8, 8,
        5, 0, 8, 8, 8, 8, 8, 8, 8, 7, 7, 2, 8, 8, 0, 8, 8, 0, 8, 8, 0, 8, 8, 0, 8, 8, 4, 5, 1, 8, 8, 8, 8, 8, 8, 8, 7, 7, 7, 7,
        1, 8, 8, 5, 0, 8, 8, 8, 8, 8, 8, 8, 7, 7, 7, 7, 0, 8, 8, 0, 8, 8, 4, 5, 1, 8, 8, 8, 8, 8, 8, 8, 7, 7, 7, 7, 7, 7, 1, 8,
        8, 5, 0, 8, 8, 8, 8, 8, 8, 8, 2, 8, 8, 2, 8, 8, 3, 8, 8, 1,
    };

    static final byte[] SUN = {
        0, 3, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 2, 0, 10, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 0, 4, 0, 0, 2, 3, 0, 0, 0,
        0, 0, 0, 0, 0, 0, 0, 0, 2, 0, 0, 1, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 2, 0, 6, 0, 0, 0, 10, 0, 0, 0, 0, 0, 0, 0, 1, 0, 0,
        0, 0, 0, 0, 0, 0, 0, 4, 3, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 2, 0, 0, 1, 0, 0, 0, 0, 0, 1, 0, 0, 2, 0, 10, 0, 0, 0, 0, 0,
        0, 0, 0, 1, 0, 1, 4, 0, 0, 0, 0, 0, 0, 0, 0, 2, 3, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 0, 0,
        1, 0, 0, 2, 0, 10, 0, 0, 0, 0, 0, 0, 0, 0, 1, 0, 0, 1, 0, 3, 0, 0, 4, 0, 0, 0, 0, 0, 2, 3, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
        0, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 2, 0, 10, 0, 0, 0, 0, 0, 0, 0, 1, 0, 0, 3, 0, 0, 0, 0, 0, 0, 0, 0, 2, 3, 0, 0, 0, 0,
        0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 0, 0, 2, 0, 10, 0, 0, 0, 0, 0, 0, 0, 0, 1, 0, 3, 0, 0, 0, 0, 0, 0, 0, 0,
        4, 3, 0, 0, 0, 0, 0, 0, 0, 0, 0, 2, 0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 1, 0, 0, 2, 0, 10, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1,
        4, 0, 0, 2, 3, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 2, 0, 10, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 0, 1, 0, 0, 0,
        0, 2, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
    };

    static final byte[] MOON = {
        0, 7, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 2, 0, 0, 0, 0, 0, 2, 2, 6, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 0, 0, 0, 7, 0, 0, 0,
        0, 0, 0, 0, 1, 0, 1, 1, 3, 0, 0, 2, 0, 0, 2, 0, 0, 0, 0, 0, 0, 0, 0, 2, 4, 6, 0, 0, 0, 6, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
        0, 0, 0, 0, 0, 0, 0, 0, 7, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 0, 3, 0, 0, 2, 0, 0, 0, 0, 0, 2, 0, 0, 2, 2, 6, 0, 0, 0, 0, 0,
        0, 0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 7, 0, 0, 0, 0, 0, 0, 0, 0, 1, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0, 2, 0, 0,
        2, 0, 0, 2, 2, 6, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 2, 0, 0, 1, 0, 0, 0, 0, 0, 0, 7, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
        0, 0, 1, 2, 0, 0, 0, 0, 0, 0, 0, 0, 2, 2, 6, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 2, 0, 0, 0, 0, 0, 0, 0, 0, 0, 7, 0, 0, 0, 0,
        0, 0, 0, 0, 1, 0, 1, 0, 1, 0, 0, 0, 0, 0, 0, 2, 0, 0, 2, 4, 6, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 2, 0, 0, 0, 0, 0, 0, 0, 0,
        0, 7, 0, 0, 0, 0, 0, 0, 0, 0, 0, 3, 0, 0, 0, 0, 0, 2, 0, 0, 0, 0, 0, 2, 0, 0, 2, 2, 6, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
        1, 0, 0, 0, 7, 0, 0, 0, 0, 0, 0, 0, 0, 1, 0, 0, 2, 0, 0, 0, 0, 0, 2, 2, 6, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
        0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
    };

    /** Rows of downloadable stages that are not on the disc: 1 = yes. */
    static final byte[] DLC = {
        0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
        0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 1, 1, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
        0, 0, 0, 0, 1, 1, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
        0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 1, 1, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 1, 1, 1, 0, 0, 0,
        0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
        0, 0, 0, 0, 0, 0, 1, 1, 1, 1, 1, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 1, 1, 1, 0, 0, 0, 0, 0, 0,
        0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 1, 1, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 1, 1, 1,
        0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 0, 0, 0, 1, 1, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
        0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
        0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
    };

    /** Row of a key, or -1. */
    static int find(long key) {
        for (int i = 0; i < COUNT; i++) {
            if (KEY[i] == key) {
                return i;
            }
        }
        return -1;
    }

    /** The country digit of a key: 1 Mazuri, 2 Adabat, 3 Chun-nan, 4 Eggmanland, 5 Spagonia, 6 Apotos, 7 Empire City, 8 Shamar, 9 Holoska. */
    static int country(long key) {
        return (int) (key / 10000L);
    }

    /** 1 when the key is filed under the night branch. */
    static int night(long key) {
        return (int) (key / 1000L % 10L);
    }

    /** Country names by the country digit of a key; the same names StageNames uses. */
    private static final String[] COUNTRIES = {null, "Mazuri", "Adabat", "Chun-nan", "Eggmanland",
        "Spagonia", "Apotos", "Empire City", "Shamar", "Holoska"};

    /** The country name of a key, or null. */
    static String countryName(long key) {
        int country = country(key);
        return country > 0 && country < COUNTRIES.length ? COUNTRIES[country] : null;
    }

    /**
     * A neutral label for a row: the country and the kind of place, read from the key and from
     * the stage id by StageNames ("Apotos Day Act 1", "Spagonia Night Mission"), then the key
     * itself, which tells rows of the same stage apart. Never a name from the game's text.
     */
    static String label(int row) {
        if (row < 0 || row >= COUNT) {
            return "";
        }
        long key = KEY[row];
        String country = countryName(key);
        String first = STAGE_ID[row];
        int bar = first.indexOf('|');
        if (bar >= 0) {
            first = first.substring(0, bar);
        }
        StageNames.Info info = StageNames.parse(first.length() > 0 ? first : null);
        boolean night = night(key) == 1;
        String what;
        switch (KIND[row]) {
            case KIND_DAY_ACT:
            case KIND_NIGHT_ACT:
            case KIND_TRIAL:
            case KIND_MISSION: {
                int k = KIND[row];
                boolean act = info.kind == StageNames.KIND_DAY_ACT || info.kind == StageNames.KIND_NIGHT_ACT
                    || info.kind == StageNames.KIND_ACT;
                if (k == KIND_MISSION) {
                    // A mission row may carry the act's own stage id; the row kind decides.
                    String number = "";
                    if (act && info.subtitle.contains("MISSION ")) {
                        number = info.subtitle.substring(info.subtitle.lastIndexOf(' '));
                    }
                    what = (night ? "Night Mission" : "Day Mission") + number;
                } else if (k == KIND_TRIAL && info.kind == StageNames.KIND_BOSS) {
                    what = "Boss";
                } else if (k == KIND_TRIAL && !act) {
                    what = first.isEmpty() ? (night ? "Night" : "Day") : "Extra Stage";
                } else if (act && info.subtitle.length() > 0) {
                    what = title(info.subtitle);
                } else {
                    what = night ? "Night Act" : "Day Act";
                }
                if (k == KIND_TRIAL) {
                    what += " Challenge";
                }
                break;
            }
            case KIND_BOSS:
                what = "Boss";
                break;
            case KIND_EXTRA:
                what = "Extra Stage";
                break;
            case KIND_ENTRANCE:
                what = "Entrance";
                break;
            case KIND_TOWN:
                what = night ? "Town (night)" : "Town (day)";
                break;
            case KIND_LAB:
                what = "Lab";
                break;
            default:
                what = "Stage";
                break;
        }
        return (country != null ? country + " " : "") + what + "  #" + key;
    }

    /** "DAY ACT 1" to "Day Act 1". */
    private static String title(String upper) {
        StringBuilder sb = new StringBuilder(upper.length());
        boolean start = true;
        for (int i = 0; i < upper.length(); i++) {
            char c = upper.charAt(i);
            sb.append(start ? c : Character.toLowerCase(c));
            start = c == ' ';
        }
        return sb.toString();
    }

    /** True when the row's stage id (one of "a|b") is exactly this id. */
    static boolean hasStage(int row, String stageId) {
        if (row < 0 || row >= COUNT || stageId == null || stageId.isEmpty()) {
            return false;
        }
        String ids = STAGE_ID[row];
        int from = 0;
        while (from <= ids.length()) {
            int bar = ids.indexOf('|', from);
            int to = bar < 0 ? ids.length() : bar;
            if (to - from == stageId.length() && ids.regionMatches(from, stageId, 0, stageId.length())) {
                return true;
            }
            if (bar < 0) {
                break;
            }
            from = bar + 1;
        }
        return false;
    }
}
