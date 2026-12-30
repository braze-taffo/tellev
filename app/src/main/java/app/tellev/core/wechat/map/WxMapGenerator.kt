package app.tellev.core.wechat.map

import app.tellev.core.wechat.WX_MAP_SCHEMA_CURRENT
import app.tellev.core.wechat.WxContactPlaces
import app.tellev.core.wechat.WxDistrict
import app.tellev.core.wechat.WxFogRegion
import app.tellev.core.wechat.WxMapData
import app.tellev.core.wechat.WxModuleContext
import app.tellev.core.wechat.WxModulePrompt
import app.tellev.core.wechat.WxModuleTaskKinds
import app.tellev.core.wechat.WxPlace
import app.tellev.core.wechat.WxTerrain
import app.tellev.core.wechat.wxModuleMaterials
import app.tellev.core.wechat.wxModulePromptHead
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

/**
 * 地图初始化 / 全量替换 / 增量修改的 prompt 构建与回复解析
 * （V2 docs/WECHAT_NEARBY_V2_DESIGN.md §10.2 / §10.3 / §10.4 / §4.4）。
 * 纯函数 + JVM 可测：输入是采集好的材料快照（[WxModuleContext] + 少量档案字段），
 * AI 调用由模块侧走 `runModuleTask`。解析宽容：字段缺省给默认、坐标非法置 -1。
 */
internal object WxMapGenerator {

    /** 初始化 / 全量替换的输入快照（材料走 [WxModuleContext]，生成器只吃数据，不碰宿主）。 */
    data class WxMapInitInput(
        /** 按 §2.4 配置裁好的材料（角色卡 / 世界书 / 正文 / 聊天 / 联系人 / 朋友圈 / 附近的人 / 同城动态 / 我）。 */
        val context: WxModuleContext = WxModuleContext(),
        /** 现有地点词典（初始化 = 空；全量替换时带上，★ = 用户改过名）。 */
        val existingPlaces: List<WxPlace> = emptyList(),
        /** 已有远方区域名（沿用，不另起名）。 */
        val existingFogRegions: List<String> = emptyList(),
    )

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** 模块请求的系统提示词（一次声明角色与输出纪律；user turn 携带全部输入与 schema）。 */
    const val SYSTEM_PROMPT =
        "你是微信「地图」功能的世界观地理编辑。你的任务是根据用户给到的世界观材料与正文剧情，" +
            "整理并合理扩展出一份结构化的地点词典 JSON，供程序在可缩放画布上自动渲染平面地图。" +
            "材料里明确写到的地方必须收录；材料里提到的地点较少时，要在世界观框架内合理扩展出街区、道路与日常场所，" +
            "但不得与既有设定冲突，也不要引入世界观之外的东西。只输出一个合法的 JSON 对象，不要输出解释、" +
            "markdown 之外的任何文字。"

    /** 增量的空反馈默认指令（V2 §4.4 末尾原文）。 */
    const val DEFAULT_INC_FEEDBACK =
        "规划所有待规划地名，并检查结构（道路是否成路、片区是否合理）；没有问题就只输出空数组和 note。"

    // ------------------------------------------------------------------
    // 初始化（§10.2）
    // ------------------------------------------------------------------

    /** 地图类任务的 head：三段式定稿模板（设计 §6.5）+ 现系统提示词的角色定位（文本不改，只挪位置）。 */
    private fun mapHead(kind: String): String =
        wxModulePromptHead(kind) + "\n\n" + SYSTEM_PROMPT

    /** 组装初始化 prompt：三段式（§10.2 文本不改，【任务】从最前挪进 task 段）。 */
    fun buildInitPrompt(input: WxMapInitInput): WxModulePrompt {
        val materials = buildString { appendMaterialSections(input) }
        val task = buildString {
            appendLine("【任务】为微信地图初始化「世界 / 城市名 + 地点词典」。地点词典是程序自绘底图的数据真相：")
            appendLine("本地地点要给归一化坐标，同一条路上的地点写同一个 road 名，片区名必须基于世界观。")
            appendLine("地点名就是地点的唯一标识，全图不能重名。")
            appendLine()
            appendInitOutput()
            appendThemeSection()
            appendTypeSection()
            appendSizeSection()
            appendInitRules()
        }
        return WxModulePrompt(
            head = mapHead(WxModuleTaskKinds.MAP_INIT),
            materials = wxModuleMaterials(materials),
            task = task,
        )
    }

    /** 全量替换 prompt（§10.3）：初始化三段基础上改任务段、加 ★ 地点名清单与规则 8。 */
    fun buildFullPrompt(input: WxMapInitInput): WxModulePrompt {
        val materials = buildString {
            appendMaterialSections(input, nearbyNote = true)
            appendLine("【现有地图的地点名】（★ = 用户亲手改过名，新地图里对应的地点必须沿用这个名字）")
            appendLine(input.existingPlaces.joinToString("、") { p -> (if (p.renamedByUser) "★" else "") + p.name })
        }
        val task = buildString {
            appendLine("【任务】用户要求重新规划微信地图。请把它当作一次全新的规划：可以增删、搬迁、改名地点，")
            appendLine("重新划分片区；远方区域默认沿用，重大扩展才新增。输出与初始化完全相同结构的 JSON。")
            appendLine()
            appendInitOutput()
            appendThemeSection()
            appendTypeSection()
            appendSizeSection()
            appendInitRules()
            appendLine("【硬性规则】在初始化规则之上追加：")
            appendLine("13. 材料里明确出现的地名、以及带 ★ 标记的用户自定义名称必须保留，不可删改；")
            appendLine("   已带坐标的既有地点尽量沿用其大致方位，保持空间记忆连续性。")
            appendLine("14. 若材料中已给出【已有远方区域】，默认沿用原名并补齐其 direction 字段，")
            appendLine("   仅在世界观出现重大扩展时可新增；不要为了凑数创建远方区域。")
        }
        return WxModulePrompt(
            head = mapHead(WxModuleTaskKinds.MAP_FULL),
            materials = wxModuleMaterials(materials),
            task = task,
        )
    }

    /** 初始化 / 全量共用的材料段（§10.2 的段顺序；空材料跳过）。 */
    private fun StringBuilder.appendMaterialSections(input: WxMapInitInput, nearbyNote: Boolean = false) {
        val ctx = input.context
        fun section(header: String, body: String) {
            if (body.isBlank()) return
            appendLine(header)
            appendLine(body)
            appendLine()
        }
        section("【世界观（角色卡）】", ctx.character)
        section("【世界书设定】", ctx.worldBook)
        section("【最近剧情（正文）】", ctx.story)
        section("【微信聊天记录】", ctx.chats)
        if (ctx.contacts.isNotBlank()) {
            appendLine("【微信联系人】（home / work / hangouts 用地点名）")
            appendLine(ctx.contacts)
            appendLine()
        }
        if (ctx.nearby.isNotBlank()) {
            appendLine(if (nearbyNote) "【已互动的附近的人】（他们现在的常在地点仅供参考）" else "【已互动的附近的人】")
            appendLine(ctx.nearby)
            appendLine()
        }
        section("【同城动态】", ctx.feed)
        if (input.existingPlaces.isNotEmpty()) {
            appendLine("【材料里出现过的地名】（必须收录；带坐标的沿用）")
            appendLine(input.existingPlaces.joinToString("、") { it.name })
            appendLine()
        }
        appendLine(
            "【我的身份】" + ctx.me.ifBlank {
                "（材料里没有提供我的身份；请从正文 / 角色卡 / 世界书推断「我」（{{user}}）是谁、住哪，再把我放到地图上）"
            },
        )
        appendLine()
        if (input.existingFogRegions.isNotEmpty()) {
            appendLine("【已有远方区域（沿用，不另起名）】${input.existingFogRegions.joinToString("、")}")
            appendLine()
        }
    }

    /** 初始化 / 全量共用的输出协议（V7 §3.2 完整 JSON）。 */
    private fun StringBuilder.appendInitOutput() {
        appendLine("【输出】只输出一个 JSON 对象：")
        appendLine(
            """{
  "worldName": "世界/城市名",
  "style": "一句话风格（展示用）",
  "theme": "modern_warm",
  "scale": "district",
  "terrain": [],
  "places": [
    {"name": "地点名", "type": "见【地点类型】", "size": "M",
     "x": 0.45, "y": 0.48, "road": "所在道路名，可为空串",
     "region": "", "description": "一句话描述"}
  ],
  "districts": [
    {"name": "片区名", "direction": "C", "side": "方位一句话", "places": ["地点名"]}
  ],
  "fogRegions": [
    {"name": "远方区域名", "direction": "E", "description": "一句话描述"}
  ],
  "contactDefaults": [
    {"contactId": "联系人 id", "home": "地点名", "work": "地点名", "hangouts": ["地点名"]}
  ],
  "myPlace": "我默认所在本地地点的名字",
  "myHomes": ["我的住处地点名（有明确住处时至少 1 个；仅设定明确无固定居所时可给空数组）"],
  "myFogRegion": ""
}""",
        )
        appendLine()
    }

    /** 主题 / 尺度 / 地貌的枚举说明（V7 §3.3，接在输出协议后）。 */
    private fun StringBuilder.appendThemeSection() {
        appendLine("【地图主题（theme 只能取以下值）】")
        appendLine("* modern_warm：现代日常、微暖沿海/内陆都会、校园与社区生活")
        appendLine("* modern_dark：现代暗黑、赛博朋克、悬疑都市夜景")
        appendLine("* ancient_ink：古代城镇、武侠江湖、民国旧城")
        appendLine("* xianxia_scroll：修仙宗门、仙侠秘境、洞天福地")
        appendLine("* fantasy_parchment：西幻城镇、异世界、中世纪奇幻")
        appendLine("【地图尺度（scale 只能取以下值）】")
        appendLine("* neighborhood：单一街区/校园/村镇级（步行生活圈）")
        appendLine("* district：现代多片区城区/中小城镇级（默认最常用）")
        appendLine("* city：大型完整城市级")
        appendLine("* region：修仙大宗门群/郡县广域级")
        appendLine("【自然地貌（terrain）】")
        appendLine("* 示例里的空数组只是占位，**不要照抄示例**；仅当世界观明确包含靠海、临江、依山、森林等地理特征时给 1~2 个，无明显地貌给 []。")
        appendLine("* type 按实际地理选：临海 sea / 临江或穿城河 river / 依山 mountain / 森林 forest；只提到「江」「河」「望江」的给 river，不要给 sea。")
        appendLine("* side 按世界观里的真实方位填（城市南边临海就写 S，西边靠山就写 W），并让远方区域 / 片区的方位描述与之自洽；不要默认写 E。")
        appendLine("* sea / river 给 name：海名 / 江名（如「东海」「碧落江」），2~6 字；mountain / forest 的 name 可留空。")
        appendLine()
    }

    /** 占地规模（V7 §3.3）：initialize / 增量共用。 */
    private fun StringBuilder.appendSizeSection() {
        appendLine("【占地规模（size）】")
        appendLine("* S：小型门店或单点设施（便利店、咖啡馆、小店、酒吧、茶楼、亭台）")
        appendLine("* M：中型建筑或普通社区（公寓楼、普通小区、写字楼、独栋宅院、客栈、医馆、影院）")
        appendLine("* L：大型公共设施或广阔场地（公园、大型购物中心、三甲医院、枢纽车站、大型广场、宗门主区）")
        appendLine()
    }

    /** 初始化 / 全量 / 增量共用的类型清单（type 只描述建筑形态，AI 按世界观选组）。 */
    internal fun StringBuilder.appendTypeSection() {
        appendLine("【地点类型】type 只描述【建筑形态】，不描述「谁的什么」；按世界观选组，混搭世界观可并用：")
        appendLine("* 通用：park 公园、square 广场、market 商场·集市·坊市、school 学校·书院、")
        appendLine("  restaurant 餐厅·酒楼、shop 商店·铺子、temple 寺庙·道观")
        appendLine("* 现代：apartment 公寓楼、house 住宅·民居、work 写字楼·公司、cafe 咖啡店、bar 酒吧、")
        appendLine("  hospital 医院、cinema 影院、gym 健身房、station 车站、hotel 酒店")
        appendLine("* 古代：courtyard 宅院、inn 客栈、teahouse 茶楼、yamen 衙门、clinic 医馆、stage 戏台")
        appendLine("* 修仙：sect 宗门、cave 洞府、alchemy 丹房、arena 演武场、pavilion 楼阁、spring 灵泉")
        appendLine("* 以上都不像：other")
        appendLine("「家 / 住处」不是类型：某人住哪由 contactDefaults.home 指向地点名表达，")
        appendLine("多户同住一栋公寓时各自 home 指向同一个 apartment 地点；我自己的住处写进 myHomes。")
        appendLine()
    }

    /** 初始化 / 全量共用的硬性规则 1–12（V7 §3.4：修掉编号重复、myHomes 表述冲突与远方区域重划冲突）。 */
    private fun StringBuilder.appendInitRules() {
        appendLine("【硬性规则】")
        appendLine("1. 本地地点（region 为空串）10~16 个，不超过 16。材料里明确写到的本地地点必须全部收录；")
        appendLine("   除材料地名外，无论材料多少，都要补齐该世界观下的公共地标与日常场所——")
        appendLine("   现代城市参考：医院、公园、商场/超市、写字楼、酒吧、车站、酒店；古代城镇参考：衙门、客栈、集市、")
        appendLine("   寺庙、书院、医馆；修仙门派参考：宗门、坊市、丹房、演武场、灵泉、客栈。按城市规模与世界观取用，")
        appendLine("   没有世界观依据的不要硬塞，也不要与既有设定矛盾。")
        appendLine("   每个本地地点给 x/y ∈ 0.08..0.92，用于表达真实相对方位与邻近度（例如公寓楼下的便利店应紧邻该公寓），")
        appendLine("   整体尽量舒展分布到画布各象限，两两点距 ≥ 0.06，不许重叠、越界、缺坐标。")
        appendLine("2. 地点最小单位是「一座独立建筑或一个独立场所」。禁止建筑内部空间（走廊、房间、客厅、大厅等）；")
        appendLine("   同一栋公寓的多户共用同一个地点。地点名用建筑/场所名。")
        appendLine("3. 地点名全图唯一。同类场所用「道路或片区 + 类型」区分（梧桐街咖啡店 / 滨江路咖啡店）。")
        appendLine("4. 远方地点的 region 填对应区域名、坐标 x/y 均填 -1，不占本地名额、不进主图。")
        appendLine("5. 同一条道路上的地点写同一个 road 名，每条路至少 2 个地点；同路地点的 x/y 尽量呈合理连贯走向。")
        appendLine("6. districts 给 1~4 个片区，places 精确引用本地地点名，direction 给明确罗盘方位")
        appendLine("   （主角核心活动片区优先放 C），且必须与片区内地点的实际坐标方位一致。")
        appendLine("7. fogRegions：**可以给空数组**。只收录世界观/剧情里明确提到、而且远到本地地图放不下的区域，")
        appendLine("   建议 0~3 个；每个必须给明确且互不冲突的 direction（禁止 C），并与 description 中的方位严格一致。")
        appendLine("   不要为了凑数硬造远方区域。")
        appendLine("8. contactDefaults 精确引用地点名；同楼住户 home 指向同一个公寓地点。myPlace 必须是某个本地地点名。")
        appendLine("9. type 只能取【地点类型】列出的值，不要自造类型；拿不准就用 other。")
        appendLine("10. 必须把「我」放到地图上：myPlace 写我此刻所在的本地地点名——优先按【我的身份】与正文判断")
        appendLine("    （在我的住处、工作地，或剧情里我正在的地方）；myHomes 写我的住处（本地地点名）：")
        appendLine("    有明确住处时至少 1 个，可以和 myPlace 相同；**仅当设定明确无固定居所时才可给空数组**。")
        appendLine("    正文没有明确说明我在远方时，myFogRegion 留空串。")
        appendLine("11. 住宅类地点按阶层金字塔给：高档 1 个（大平层/府邸/洞府这类少数人独占的）、")
        appendLine("    中产 2~3 个（小区/普通宅院/宗门居所）、普通与低收入 2~3 个（公寓/城中村/长住酒店/客栈/坊市陋巷），")
        appendLine("    按世界观时代取对应形态；总数 5~7 个，类型照【地点类型】的住宅形态取。")
        appendLine("12. 独栋（府邸/别墅/宅院/洞府）的数量：世界观设定里写明的按设定全出、名字照抄，几处就是几处；")
        appendLine("    设定里没有的，现代都市最多 1 处，古代/修仙最多 2 处；其余住宅一律是公寓楼/小区/客栈/宗门")
        appendLine("    这类多家混住的形态。独栋仍算高档住宅，不增加住宅总数。")
    }

    /** 解析初始化 / 全量替换回复；JSON 无法解析返回 null（调用方报错）。名称即 ID：districts / myPlace 里的旧 id 引用统一换算成地点名。 */
    fun parseInitReply(text: String, mapId: String, nowMillis: Long = 0L): WxMapData? {
        val root = parseJsonBody(text) ?: return null
        val places = parsePlaces(root["places"] as? JsonArray)
        // 旧协议里 districts 用 placeIds、myPlace 用 id 引用地点：按「id → 地点名」换算成名字。
        val idToName = places.mapNotNull { p -> p.id.takeIf { it.isNotBlank() } to p.name }.toMap()
        val ref: (String) -> String = { old -> idToName[old] ?: old }
        val fogRegions = parseFogRegions(root["fogRegions"] as? JsonArray)
        // 「我」的位置只收本地地点名（myHomes 住处必须是本地；myPlace 同理，远处由 myFogRegion 表达）。
        val localNames = places.filter { it.region.isEmpty() }.mapTo(HashSet()) { it.name }
        val myHomes = (root["myHomes"] as? JsonArray)
            ?.map { ref(((it as? JsonPrimitive)?.content ?: "").trim()) }
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() && it in localNames }
            ?.distinct()
            .orEmpty()
        // myPlace 无效（空 / 指向远方 / 名字不存在）时回落到第一个住处，画布上照样有「我」。
        val myPlace = ref(root.str("myPlaceId").ifEmpty { root.str("myPlace") })
            .takeIf { it in localNames }
            ?: myHomes.firstOrNull().orEmpty()
        val myFogRegion = root.str("myFogRegion").takeIf { name -> fogRegions.any { it.name == name } }.orEmpty()
        return WxMapData(
            id = mapId,
            worldName = root.str("worldName"),
            style = root.str("style"),
            theme = WxMapTheme.normalize(root.str("theme")),
            scale = WxMapScale.normalize(root.str("scale")),
            terrain = parseTerrain(root["terrain"] as? JsonArray),
            places = places,
            districts = parseDistricts(root["districts"] as? JsonArray, ref),
            fogRegions = fogRegions,
            contactDefaults = parseContactDefaults(root["contactDefaults"]),
            myPlace = myPlace,
            myHomes = myHomes,
            myFogRegion = myFogRegion,
            createdAtMillis = nowMillis,
            updatedAtMillis = nowMillis,
            mapSchema = WX_MAP_SCHEMA_CURRENT,
        )
    }

    // ------------------------------------------------------------------
    // 增量（§10.4）
    // ------------------------------------------------------------------

    /** 一条增量 update：null = AI 没给这个字段（合并时按缺省处理，只改给出来的字段）。 */
    data class WxMapIncUpdate(
        val name: String,
        val newName: String? = null,
        val type: String? = null,
        /** V7 §2.3：占地规模 S/M/L（null = AI 没给，保留原值）。 */
        val size: String? = null,
        val x: Float? = null,
        val y: Float? = null,
        val road: String? = null,
        val region: String? = null,
        val description: String? = null,
    )

    /** 一次增量回复的解析结果（add / update / remove / districts / note，V2 §4.4）。 */
    data class WxMapIncResult(
        val add: List<WxPlace> = emptyList(),
        val update: List<WxMapIncUpdate> = emptyList(),
        val remove: List<String> = emptyList(),
        val districts: List<WxDistrict> = emptyList(),
        val note: String = "",
    )

    /**
     * 组装增量 prompt（§10.4 新稿，三段式）：只处理用户反馈与待规划地名，
     * 输出 add / update / remove / districts / note。空反馈由调用方传 [DEFAULT_INC_FEEDBACK]。
     */
    fun buildIncrementalPrompt(
        context: WxModuleContext,
        placesTable: List<String>,
        userFeedback: String,
    ): WxModulePrompt {
        val materials = buildString {
            fun section(header: String, body: String) {
                if (body.isBlank()) return
                appendLine(header)
                appendLine(body)
                appendLine()
            }
            section("【世界观（角色卡）】", context.character)
            section("【世界书设定】", context.worldBook)
            section("【最近剧情（正文）】", context.story)
            if (context.contacts.isNotBlank()) {
                appendLine("【微信联系人】（home / work / hangouts 用地点名）")
                appendLine(context.contacts)
                appendLine()
            }
            appendLine("【现有地点】每行：名字｜类型｜道路｜片区｜坐标｜描述（★ = 用户改过名；○ = 待规划，没有坐标）")
            placesTable.forEach { appendLine(it) }
            appendLine()
            appendLine("【用户反馈】")
            appendLine(userFeedback.trim())
        }
        val task = buildString {
            appendLine("【任务】对现有微信地图做增量修改。只处理【用户反馈】和待规划地名涉及的内容，")
            appendLine("其余地点一个字都不要动。")
            appendLine()
            appendTypeSection()
            appendSizeSection()
            appendLine("【输出】只输出一个 JSON 对象：")
            appendLine(
                """{
  "add":    [{"name","type","size","x","y","road","region","description"}],
  "update": [{"name","newName?","type?","size?","x?","y?","road?","region?","description?"}],
  "remove": ["地点名"],
  "districts": [{"name","direction","side","places":["地点名"]}],
  "note": "一句话说明做了什么"
}""",
            )
            appendLine()
            appendLine("【规则】")
            appendLine("1. 没被反馈点名的地点，不要出现在 add / update / remove 里。")
            appendLine("2. add、update 的 name 必须与【现有地点】逐字一致。newName 仅当用户要求改名时才给。")
            appendLine("   ★ 地点的名字不能被改，除非用户明确要求。")
            appendLine("3. ○ 待规划地名：走 update 补 x / y / road / description，type 按名字和世界观判断。不要给它们改名。")
            appendLine("   新地点按【占地规模】给 size。")
            appendLine("4. 坐标 0..1，与所有现有本地地点两两距 ≥ 0.06。本地地点总数（含新增）不超过 16；")
            appendLine("   超出就不要新增，在 note 里说明。")
            appendLine("5. remove 只能是用户点名要删的地点；【微信联系人】里有人住 / 工作的地点不要删。")
            appendLine("6. districts 只输出受影响的片区（新增或成员变化），places 用地点名，direction 给明确罗盘方位。")
            appendLine("7. 远方地点走 add，region 填区域名、坐标 -1。")
            // V4 §4：规划新地点时住宅类照金字塔补，存量图不足时按最接近的形态扩。
            appendLine("8. 住宅类地点按阶层金字塔给：高档 1 个（大平层/府邸/洞府这类少数人独占的）、")
            appendLine("   中产 2~3 个（小区/普通宅院/宗门居所）、普通与低收入 2~3 个（公寓/城中村/长住酒店/客栈/坊市陋巷），")
            appendLine("   按世界观时代取对应形态；现有图缺哪档就在 add 里补哪档，类型照【地点类型】的住宅形态取。")
            // V6 §1.6：独栋数量规则（增量版：现有图独栋数够了就不再加）。
            appendLine("9. 独栋（府邸 / 别墅 / 宅院 / 洞府）的数量：世界观设定里写明的府邸、别墅、宅院、洞府")
            appendLine("   按设定全出、名字照抄，几处就是几处；设定里没有的，现代都市最多 1 处，古代 / 修仙最多 2 处；")
            appendLine("   现有图的独栋数已经够了就不再加。其余住宅一律是公寓楼 / 小区 / 客栈 / 宗门这类多家混住的形态。")
        }
        return WxModulePrompt(
            head = mapHead(WxModuleTaskKinds.MAP_INC),
            materials = wxModuleMaterials(materials),
            task = task,
        )
    }

    /** 【现有地点】的行文本：★ / ○ 标记 + 名字｜类型｜道路｜片区｜坐标｜描述。 */
    fun placeTableRows(map: WxMapData): List<String> = map.places.map { p ->
        val marker = when {
            p.renamedByUser -> "★"
            !p.planned -> "○"
            else -> ""
        }
        val district = map.districts.filter { p.name in it.places }.joinToString("/") { it.name }
        val coord = if (p.x >= 0f && p.y >= 0f) {
            String.format(java.util.Locale.ROOT, "%.2f, %.2f", p.x, p.y)
        } else {
            "无坐标"
        }
        "$marker${p.name}｜${p.type}｜${p.road}｜$district｜$coord｜${p.description}"
    }

    /** 解析增量回复；JSON 无法解析返回 null。宽容：缺键给空清单、update 的可省字段按缺省处理。 */
    fun parseIncrementReply(text: String): WxMapIncResult? {
        val root = parseJsonBody(text) ?: return null
        return WxMapIncResult(
            add = parsePlaces(root["add"] as? JsonArray),
            update = parseIncUpdates(root["update"] as? JsonArray),
            remove = (root["remove"] as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.content?.trim() }
                ?.filter { it.isNotEmpty() }
                .orEmpty(),
            districts = parseDistricts(root["districts"] as? JsonArray) { it },
            note = root.str("note"),
        )
    }

    /** 当前地图序列化成 JSON（调试 / 导出用）。 */
    fun mapToJson(map: WxMapData): String = json.encodeToString(WxMapData.serializer(), map)

    // ------------------------------------------------------------------
    // 保底模板（初始化失败 / 没配 API 时的现代都市）
    // ------------------------------------------------------------------

    fun fallbackMap(mapId: String, nowMillis: Long = 0L): WxMapData = WxMapData(
        id = mapId,
        worldName = "现代都市",
        style = "现代都市：写字楼、地铁与街角咖啡",
        theme = WxMapTheme.MODERN_WARM,
        scale = WxMapScale.DISTRICT,
        places = listOf(
            WxPlace(name = "家", type = "house", size = WxMapPlaceSizes.M, x = 0.28f, y = 0.34f, road = "人民路", description = "我住的地方", source = "fallback"),
            WxPlace(name = "公司", type = "work", size = WxMapPlaceSizes.M, x = 0.66f, y = 0.28f, road = "人民路", description = "上班的写字楼", source = "fallback"),
            WxPlace(name = "咖啡店", type = "cafe", size = WxMapPlaceSizes.S, x = 0.45f, y = 0.64f, road = "梧桐街", description = "街角的咖啡店", source = "fallback"),
            WxPlace(name = "街心公园", type = "park", size = WxMapPlaceSizes.L, x = 0.76f, y = 0.68f, road = "", description = "散步的好地方", source = "fallback"),
            WxPlace(name = "市立医院", type = "hospital", size = WxMapPlaceSizes.L, x = 0.52f, y = 0.42f, road = "梧桐街", description = "看病的地方", source = "fallback"),
            WxPlace(name = "市民广场", type = "square", size = WxMapPlaceSizes.L, x = 0.34f, y = 0.72f, road = "", description = "晚上有人跳广场舞", source = "fallback"),
        ),
        myPlace = "家",
        myHomes = listOf("家"),
        createdAtMillis = nowMillis,
        updatedAtMillis = nowMillis,
        mapSchema = WX_MAP_SCHEMA_CURRENT,
    )

    // ------------------------------------------------------------------
    // 解析内部
    // ------------------------------------------------------------------

    /** 剥 ```json 围栏 / 前后杂文，取出 JSON 对象文本；无效返回 null。 */
    private fun parseJsonBody(text: String): JsonObject? {
        val fenced = Regex("```(?:json)?\\s*([\\s\\S]*?)```", RegexOption.IGNORE_CASE).find(text)
        val body = fenced?.groupValues?.get(1) ?: text
        val start = body.indexOf('{')
        val end = body.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return runCatching {
            json.parseToJsonElement(body.substring(start, end + 1)).jsonObject
        }.getOrNull()
    }

    private fun parsePlaces(array: JsonArray?): List<WxPlace> {
        if (array == null) return emptyList()
        val out = mutableListOf<WxPlace>()
        val seenNames = HashSet<String>()
        for (element in array) {
            val obj = element as? JsonObject ?: continue
            val name = obj.str("name").trim()
            if (name.isEmpty() || !seenNames.add(name)) continue
            // 最小单位是独立建筑 / 场所：模型偶尔仍会吐出走廊、房间这类室内子空间，直接丢弃。
            if (INDOOR_SUBSPACE.containsMatchIn(name)) continue
            out += WxPlace(
                // 名称即 ID：id 字段只为兼容旧协议读取（引用换算用），不再参与身份。
                id = obj.str("id").trim(),
                name = name,
                type = WxMapPlaceTypes.normalize(obj.str("type")),
                // V7 §2.3：合法 S/M/L 收下；缺失 / 非法留空串，布局时按类型默认表补。
                size = WxMapPlaceSizes.normalize(obj.str("size")),
                x = obj.coord("x"),
                y = obj.coord("y"),
                road = obj.str("road").trim(),
                region = obj.str("region").trim(),
                description = obj.str("description").trim(),
                source = "ai",
                planned = true,
            )
        }
        return out
    }

    /** 片区引用：新协议 places 存地点名；旧协议 placeIds 存 id，由 [ref] 换算成名字。 */
    private fun parseDistricts(array: JsonArray?, ref: (String) -> String): List<WxDistrict> {
        if (array == null) return emptyList()
        val out = mutableListOf<WxDistrict>()
        for (element in array) {
            val obj = element as? JsonObject ?: continue
            val name = obj.str("name").trim()
            if (name.isEmpty()) continue
            val refs = (obj["places"] as? JsonArray) ?: (obj["placeIds"] as? JsonArray)
            val side = obj.str("side").trim()
            // V7 §2.1：direction 缺失时先从 direction / side 文字提取方位；仍空由布局按质心推断。
            val direction = WxMapDirection.normalize(obj.str("direction"), allowCenter = true)
                .ifEmpty { WxMapDirection.extract(obj.str("direction") + " " + side) }
            out += WxDistrict(
                name = name,
                places = refs
                    ?.mapNotNull { (it as? JsonPrimitive)?.content?.trim() }
                    ?.filter { it.isNotEmpty() }
                    ?.map(ref)
                    .orEmpty(),
                side = side,
                direction = direction,
            )
        }
        return out.distinctBy { it.name }
    }

    private fun parseFogRegions(array: JsonArray?): List<WxFogRegion> {
        if (array == null) return emptyList()
        val out = mutableListOf<WxFogRegion>()
        for (element in array) {
            val obj = element as? JsonObject ?: continue
            val name = obj.str("name").trim()
            if (name.isEmpty()) continue
            val description = obj.str("description").trim()
            // V7 §2.1 / §4.3：远方区域禁止 C；缺失时先从 description 正则提取，再空由布局按空闲方位补。
            val direction = WxMapDirection.normalize(obj.str("direction"), allowCenter = false)
                .ifEmpty { WxMapDirection.extract(obj.str("direction") + " " + description) }
            out += WxFogRegion(name = name, description = description, direction = direction)
        }
        return out.distinctBy { it.name }
    }

    /** 自然地貌（V7 §2.1）：type / side 任一非法即丢弃；同名类型去重，最多 2 个。 */
    private fun parseTerrain(array: JsonArray?): List<WxTerrain> {
        if (array == null) return emptyList()
        val out = mutableListOf<WxTerrain>()
        for (element in array) {
            val obj = element as? JsonObject ?: continue
            val type = obj.str("type").trim().lowercase()
            if (type !in TERRAIN_TYPES) continue
            val side = WxMapDirection.normalize(obj.str("side"), allowCenter = false)
            if (side.isEmpty()) continue
            if (out.any { it.type == type }) continue
            // 海 / 江的名字：宽容解析，超长截断；山 / 林名允许但一般不画。
            val name = obj.str("name").trim().take(12)
            out += WxTerrain(type = type, side = side, name = name)
            if (out.size >= 2) break
        }
        return out
    }

    private val TERRAIN_TYPES = setOf("sea", "river", "mountain", "forest")

    /** contactDefaults 兼容两种形态：数组 [{contactId, home, work, hangouts}] 或对象 {contactId: {...}}。 */
    private fun parseContactDefaults(element: JsonElement?): Map<String, WxContactPlaces> {
        val out = mutableMapOf<String, WxContactPlaces>()
        when (element) {
            is JsonArray -> for (item in element) {
                val obj = item as? JsonObject ?: continue
                val id = obj.str("contactId").trim().ifBlank { obj.str("id").trim() }
                if (id.isEmpty()) continue
                out[id] = WxContactPlaces(
                    home = obj.str("home").trim().ifEmpty { null },
                    work = obj.str("work").trim().ifEmpty { null },
                    hangouts = (obj["hangouts"] as? JsonArray)
                        ?.mapNotNull { (it as? JsonPrimitive)?.content?.trim() }
                        ?.filter { it.isNotEmpty() }
                        .orEmpty(),
                )
            }
            is JsonObject -> for ((id, value) in element) {
                val obj = value as? JsonObject ?: continue
                out[id] = WxContactPlaces(
                    home = obj.str("home").trim().ifEmpty { null },
                    work = obj.str("work").trim().ifEmpty { null },
                    hangouts = (obj["hangouts"] as? JsonArray)
                        ?.mapNotNull { (it as? JsonPrimitive)?.content?.trim() }
                        ?.filter { it.isNotEmpty() }
                        .orEmpty(),
                )
            }
            else -> Unit
        }
        return out
    }

    /** 增量 update：只有出现且合法的字段才算「给了」。 */
    private fun parseIncUpdates(array: JsonArray?): List<WxMapIncUpdate> {
        if (array == null) return emptyList()
        val out = mutableListOf<WxMapIncUpdate>()
        for (element in array) {
            val obj = element as? JsonObject ?: continue
            val name = obj.str("name").trim()
            if (name.isEmpty()) continue
            out += WxMapIncUpdate(
                name = name,
                newName = obj.str("newName").ifEmpty { null },
                type = obj.str("type").ifEmpty { null },
                size = WxMapPlaceSizes.normalize(obj.str("size")).ifEmpty { null },
                x = obj.optCoord("x"),
                y = obj.optCoord("y"),
                road = obj.str("road").ifEmpty { null },
                region = obj.str("region").ifEmpty { null },
                description = obj.str("description").ifEmpty { null },
            )
        }
        return out
    }

    /** 建筑内部空间的名字片段：不是地图上的独立地点，解析时丢弃。 */
    private val INDOOR_SUBSPACE = Regex(
        "走廊|楼道|楼梯间?|电梯间?|门厅|玄关|房间|卧室|客厅|卫生间|浴室|厨房|阳台|门口",
    )

    
    private fun JsonObject.str(key: String): String = (this[key] as? JsonPrimitive)?.content?.trim().orEmpty()

    /** 坐标宽容解析：数字且在 0..1 才收，否则 -1（= 缺坐标，交引擎补位）。 */
    private fun JsonObject.coord(key: String): Float {
        val primitive = this[key] as? JsonPrimitive ?: return -1f
        val value = primitive.content.toFloatOrNull() ?: return -1f
        return if (value >= 0f && value <= 1f) value else -1f
    }

    /** 增量 update 的坐标：只有给到合法 0..1 才收（null = 没给 / 不合法）。 */
    private fun JsonObject.optCoord(key: String): Float? {
        val primitive = this[key] as? JsonPrimitive ?: return null
        val value = primitive.content.toFloatOrNull() ?: return null
        return if (value >= 0f && value <= 1f) value else null
    }
}
