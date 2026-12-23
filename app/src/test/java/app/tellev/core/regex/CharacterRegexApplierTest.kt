package app.tellev.core.regex

import app.tellev.core.model.MessageRole
import app.tellev.core.model.GenerationPreset
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.put
import kotlinx.serialization.json.JsonPrimitive
import app.tellev.core.storage.CharacterImporter
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CharacterRegexApplierTest {
    @Test fun `match tokens reuse the template but resolve each global match separately`() {
        val preset = presetWith(
            """{"findRegex":"/item([0-9])/g","replaceString":"{{MaTcH}}:$1:$0:$&","placement":[2],"markdownOnly":true}""",
        )
        assertEquals("item1:1:item1:$& item2:2:item2:$&",
            CharacterRegexApplier.applyForDisplay("item1 item2", MessageRole.Character, null, preset = preset))
    }

    @Test
    fun `prompt template filter strips leftover EJS blocks from the prompt only`() {
        try {
            CharacterRegexApplier.promptTemplateFilter = CharacterRegexApplier.PROMPT_TEMPLATE_FILTER
            val text = "keep <%_ if (x) { _%>code<%_ } _%> tail <%= y %>"
            // ST handleFilterInstall: promptOnly on user/assistant/reasoning; the stored floor is formatted by render_permanent.
            assertEquals("keep code tail ", CharacterRegexApplier.applyForPrompt(text, MessageRole.Character, null, depth = 0))
            assertEquals("keep code tail ", CharacterRegexApplier.applyForPrompt(text, MessageRole.User, null, depth = 0))
            assertEquals(text, CharacterRegexApplier.applyForDisplay(text, MessageRole.Character, null))
            assertEquals("probe 42", CharacterRegexApplier.applyForPrompt("probe 42", MessageRole.User, null, depth = 0))
        } finally {
            CharacterRegexApplier.promptTemplateFilter = JsonArray(emptyList())
        }
    }

    @Test
    fun `optional emoji is treated as one code point by the literal filter`() {
        for (pattern in listOf("/ab😀?/u", "/ab😀{0,1}/u")) {
            val preset = presetWith("""{"findRegex":"$pattern","replaceString":"OK","placement":[2],"promptOnly":true}""")
            assertEquals("OK", CharacterRegexApplier.applyForPrompt("ab", MessageRole.Assistant, null, depth = 0, preset = preset))
        }
    }

    @Test(timeout = 2_000)
    fun `expired prompt regex budget preserves input and reports the skipped script`() {
        // Newer JVMs optimize (a+)+$. Its expired budget exercises the same
        // fallback deterministically. The backreference forces backtracking.
        assertPromptRegexTimesOut("/(a+)+$/", budgetMs = 0)
        assertPromptRegexTimesOut("""/((a+)+)\\1$/""", budgetMs = 10)
    }

    private fun assertPromptRegexTimesOut(pattern: String, budgetMs: Long) {
        val preset = presetWith(
            """{"scriptName":"Slow rule","findRegex":"$pattern","replaceString":"OK","placement":[2],"promptOnly":true}""",
        )
        val input = "a".repeat(40) + "!"
        val diagnostics = mutableListOf<CharacterRegexApplier.RegexDiagnostic>()
        val previousBudget = CharacterRegexApplier.scriptBudgetMs
        try {
            CharacterRegexApplier.scriptBudgetMs = budgetMs
            assertEquals(input, CharacterRegexApplier.applyForPrompt(
                input, MessageRole.Assistant, null, depth = 0, preset = preset,
                onDiagnostic = { diagnostics.add(it) },
            ))
            assertEquals("Slow rule", diagnostics.single().scriptName)
            assertTrue(diagnostics.single().message.contains("budget exceeded"))
        } finally {
            CharacterRegexApplier.scriptBudgetMs = previousBudget
        }
    }

    @Test
    fun `applyForDisplay runs enabled character regex for AI output`() {
        val card = CharacterImporter().importFromJson(
            """
            {
                "spec": "chara_card_v3",
                "spec_version": "3.0",
                "data": {
                    "name": "Regex Card",
                    "description": "",
                    "extensions": {
                        "regex_scripts": [
                            {
                                "id": "r1",
                                "scriptName": "Render",
                                "findRegex": "/\\[start\\]/g",
                                "replaceString": "<body>ok</body>",
                                "placement": [2],
                                "disabled": false
                            }
                        ]
                    }
                }
            }
            """.trimIndent(),
        )

        val result = CharacterRegexApplier.applyForDisplay("[start]", MessageRole.Character, card)

        assertEquals("<body>ok</body>", result)
    }

    @Test
    fun `applyForDisplay skips scripts whose id is in disabledScriptIds`() {
        val card = CharacterImporter().importFromJson(
            """
            {
                "spec": "chara_card_v3",
                "spec_version": "3.0",
                "data": {
                    "name": "Regex Card",
                    "extensions": {
                        "regex_scripts": [
                            {
                                "id": "r1",
                                "scriptName": "Render",
                                "findRegex": "/\\[start\\]/g",
                                "replaceString": "<body>ok</body>",
                                "placement": [2],
                                "disabled": false
                            }
                        ]
                    }
                }
            }
            """.trimIndent(),
        )

        // No disabled ids → script applies.
        assertEquals(
            "<body>ok</body>",
            CharacterRegexApplier.applyForDisplay("[start]", MessageRole.Character, card),
        )

        // The card's own disabled flag is authoritative.
        val disabledCard = CharacterRegexApplier.withScriptEnabled(card, "r1", enabled = false)
        assertEquals(
            "[start]",
            CharacterRegexApplier.applyForDisplay("[start]", MessageRole.Character, disabledCard),
        )
    }

    @Test
    fun `summarizeScripts exposes id and name with findRegex fallback`() {
        val card = CharacterImporter().importFromJson(
            """
            {
                "spec": "chara_card_v3",
                "spec_version": "3.0",
                "data": {
                    "name": "Regex Card",
                    "extensions": {
                        "regex_scripts": [
                            { "id": "r1", "scriptName": "Render", "findRegex": "/a/g", "placement": [2] },
                            { "findRegex": "/b/g", "placement": [2] }
                        ]
                    }
                }
            }
            """.trimIndent(),
        )
        val array = card.raw
            .getValue("data").jsonObject
            .getValue("extensions").jsonObject
            .getValue("regex_scripts") as JsonArray

        val summaries = CharacterRegexApplier.summarizeScripts(array)

        assertEquals(2, summaries.size)
        assertEquals("r1", summaries[0].id)
        assertEquals("Render", summaries[0].name)
        // No id → index-based key; no scriptName → fall back to findRegex.
        assertEquals("idx:1", summaries[1].id)
        assertEquals("/b/g", summaries[1].name)
    }
    @Test
    fun `display and prompt modes honor flags depth captures and character macros`() {
        val card = CharacterImporter().importFromJson(
            """
            {
              "spec":"chara_card_v3",
              "spec_version":"3.0",
              "data":{
                "name":"Alice",
                "extensions":{"regex_scripts":[
                  {
                    "id":"display",
                    "findRegex":"/(STATE)/g",
                    "replaceString":"<body>{{char}}/{{user}}-$1</body>",
                    "placement":[2],
                    "markdownOnly":true
                  },
                  {
                    "id":"prompt",
                    "findRegex":"/<secret>[\\s\\S]*?<\\/secret>/g",
                    "replaceString":"",
                    "placement":[2],
                    "promptOnly":true,
                    "minDepth":2,
                    "maxDepth":3
                  }
                ]}
              }
            }
            """.trimIndent(),
        )

        assertEquals(
            "<body>Alice/道友-STATE</body>",
            CharacterRegexApplier.applyForDisplay(
                "STATE",
                MessageRole.Character,
                card,
                userName = "道友",
            ),
        )
        assertEquals(
            "<secret>hidden</secret>",
            CharacterRegexApplier.applyForPrompt(
                "<secret>hidden</secret>",
                MessageRole.Character,
                card,
                depth = 1,
            ),
        )
        assertEquals(
            "",
            CharacterRegexApplier.applyForPrompt(
                "<secret>hidden</secret>",
                MessageRole.Character,
                card,
                depth = 2,
            ),
        )
    }

    @Test
    fun `javascript global flag controls first versus all replacements`() {
        fun card(findRegex: String) = CharacterImporter().importFromJson(
            """
            {
              "spec":"chara_card_v3",
              "spec_version":"3.0",
              "data":{
                "name":"Regex",
                "extensions":{"regex_scripts":[{
                  "findRegex":"$findRegex",
                  "replaceString":"[$1]",
                  "placement":[2]
                }]}
              }
            }
            """.trimIndent(),
        )

        assertEquals("[x]x", CharacterRegexApplier.applyForDisplay("xx", MessageRole.Character, card("/(x)/")))
        assertEquals("[x][x]", CharacterRegexApplier.applyForDisplay("xx", MessageRole.Character, card("/(x)/g")))
    }

    @Test
    fun `normal display and prompt phases merge preset before card like ST SCRIPT_TYPES`() {
        val card = CharacterImporter().importFromJson(
            """{"spec":"chara_card_v3","spec_version":"3.0","data":{"name":"C","extensions":{"regex_scripts":[
              {"findRegex":"/x/g","replaceString":"card","placement":[2]},
              {"findRegex":"/SHOW/g","replaceString":"<details>shown</details>","placement":[2],"markdownOnly":true}
            ]}}}""",
        )
        val preset = GenerationPreset(
            id = "p", name = "p", providerType = "openai",
            extensions = buildJsonObject { putJsonArray("regex_scripts") {
                add(buildJsonObject {
                    put("findRegex", "/card/g"); put("replaceString", "preset")
                    put("placement", buildJsonArray { add(JsonPrimitive(2)) })
                })
                add(buildJsonObject {
                    put("findRegex", "/SECRET/g"); put("replaceString", "")
                    put("placement", buildJsonArray { add(JsonPrimitive(2)) }); put("promptOnly", true)
                })
            } },
        )

        assertEquals("card", CharacterRegexApplier.applyNormal("x", MessageRole.Character, card, preset))
        assertEquals(
            "<details>shown</details>",
            CharacterRegexApplier.applyForDisplay("SHOW", MessageRole.Character, card, preset = preset, includeNormal = false),
        )
        assertEquals(
            "",
            CharacterRegexApplier.applyForPrompt("SECRET", MessageRole.Character, card, depth = 0, preset = preset, includeNormal = false),
        )
    }

    @Test
    fun `edit skips normal scripts unless runOnEdit is true`() {
        val card = CharacterImporter().importFromJson(
            """{"spec":"chara_card_v3","spec_version":"3.0","data":{"name":"C","extensions":{"regex_scripts":[
              {"findRegex":"/a/g","replaceString":"b","placement":[2]},
              {"findRegex":"/b/g","replaceString":"c","placement":[2],"runOnEdit":true}
            ]}}}""",
        )
        assertEquals("a", CharacterRegexApplier.applyNormal("a", MessageRole.Character, card, isEdit = true))
        assertEquals("c", CharacterRegexApplier.applyNormal("b", MessageRole.Character, card, isEdit = true))
    }

    @Test
    fun `world info prompt path runs only promptOnly scripts like SillyTavern`() {
        // Regression guard locking in the ST 1.18 semantics found during the
        // adversarial review: world-info entries are fetched with isPrompt=true
        // (world-info.js:5086), and the regex engine only runs normal scripts
        // when neither isMarkdown nor isPrompt is set (regex engine.js:348-354).
        // So on WI text, only promptOnly scripts may run; unflagged (normal)
        // scripts must NOT touch world-info content.
        val card = CharacterImporter().importFromJson(
            """{"spec":"chara_card_v3","spec_version":"3.0","data":{"name":"C","extensions":{"regex_scripts":[
              {"findRegex":"/ALPHA/g","replaceString":"beta","placement":[5],"promptOnly":true},
              {"findRegex":"/GAMMA/g","replaceString":"delta","placement":[5]}
            ]}}}""",
        )

        assertEquals("beta and GAMMA", CharacterRegexApplier.applyWorldInfoForPrompt("ALPHA and GAMMA", card))
    }

    @Test
    fun `unescaped slashes inside a pattern are not treated as the delimiter`() {
        // 梦鲸思客V4 ships `[🦋美化]思客大调查` with an unescaped closing slash:
        //   /^<dream_big_discuss>\s*([\s\S]*?)\s*</dream_big_discuss>/gm
        // SillyTavern's regexFromString splits at the LAST slash, so the pattern
        // keeps `</dream_big_discuss>`. Splitting at the first slash produced the
        // flags "dream_big_discuss>/gm", dropped the rule, and left the raw
        // <dream_big_discuss>/<q>/<a> text visible in the chat.
        val card = CharacterImporter().importFromJson(
            """{"spec":"chara_card_v3","spec_version":"3.0","data":{"name":"C","extensions":{"regex_scripts":[
              {"findRegex":"/^<dream_big_discuss>\\s*([\\s\\S]*?)\\s*</dream_big_discuss>/gm","replaceString":"<body>panel:$1</body>","placement":[2],"markdownOnly":true}
            ]}}}""",
        )

        val message = "<dream_big_discuss>\n<q content=\"问\">\n<a>答</a>\n</q>\n</dream_big_discuss>"

        assertEquals(
            "<body>panel:<q content=\"问\">\n<a>答</a>\n</q></body>",
            CharacterRegexApplier.applyForDisplay(message, MessageRole.Character, card),
        )

        // The escaped spelling (`<\/dream_big_discuss>`) is the conservative way
        // for a preset to write the same rule: JavaScript treats `\/` as `/`, and
        // both SillyTavern's splitter and this one produce the same pattern.
        val escapedCard = CharacterImporter().importFromJson(
            """{"spec":"chara_card_v3","spec_version":"3.0","data":{"name":"C","extensions":{"regex_scripts":[
              {"findRegex":"/^<dream_big_discuss>\\s*([\\s\\S]*?)\\s*<\\/dream_big_discuss>/gm","replaceString":"<body>panel:$1</body>","placement":[2],"markdownOnly":true}
            ]}}}""",
        )

        assertEquals(
            "<body>panel:<q content=\"问\">\n<a>答</a>\n</q></body>",
            CharacterRegexApplier.applyForDisplay(message, MessageRole.Character, escapedCard),
        )
    }

    @Test
    fun `rules that strip trailing wrapper tags still run`() {
        // `[🥷隐藏]隐藏多余格式内容` and `[🥷隐藏]删除额外标签` also carry unescaped
        // closing slashes. When they were dropped, every message kept its tail:
        // `</dream_after_format> </dream_plot>`.
        val card = CharacterImporter().importFromJson(
            """{"spec":"chara_card_v3","spec_version":"3.0","data":{"name":"C","extensions":{"regex_scripts":[
              {"findRegex":"/(<dream_body>|</dream_body>|<dream_after_format>|</dream_after_format>)(?:\\r?\\n)?/g","replaceString":"","placement":[2],"markdownOnly":true,"promptOnly":true},
              {"findRegex":"/(</think>|</dream_delete>|<dream_done/>|<dream_plot>|</dream_plot>|<paragraph>|</paragraph>|<dream_check_done/>)/g","replaceString":"","placement":[2],"markdownOnly":true,"promptOnly":true},
              {"findRegex":"/<UpdateVariable>[\\s\\S]*?</UpdateVariable>/gi","replaceString":"","placement":[2],"markdownOnly":true}
            ]}}}""",
        )

        val message = "<dream_body>正文</dream_body> </dream_after_format> </dream_plot>" +
            "<UpdateVariable>{\"a\":1}</UpdateVariable>"

        assertEquals(
            "正文  ",
            CharacterRegexApplier.applyForDisplay(message, MessageRole.Character, card),
        )
    }

    @Test
    fun `illegal trailing letters fall back to the whole literal as pattern`() {
        // SillyTavern: when m[3] is not a legal flag set it compiles the entire
        // input as a pattern, so `/a/b` matches the literal text "/a/b" instead of
        // becoming the pattern `a` with the (illegal) flag `b`.
        val card = CharacterImporter().importFromJson(
            """{"spec":"chara_card_v3","spec_version":"3.0","data":{"name":"C","extensions":{"regex_scripts":[
              {"findRegex":"/a/b","replaceString":"HIT","placement":[2]}
            ]}}}""",
        )

        assertEquals("xHIT", CharacterRegexApplier.applyNormal("x/a/b", MessageRole.Character, card))
    }

    /** A 思客-style reply: prose plus dream-scene tags and option blocks. */
    private fun sikeStyleMessage(blocks: Int): String = buildString {
        repeat(blocks) { i ->
            append("第").append(i).append("段正文:他说了一句话。她回答了他。剧情继续推进,文字平淡而绵长,像一条静静流淌的河。\n\n")
            append("<dream_scene>\n<date> 第").append(i).append("天 </date>\n<time> 上午 </time>\n<location> 学校 </location>\n</dream_scene>\n\n")
            append("<dream_option id=o").append(i).append(">\n<strong>A.</strong> 选项内容甲\n<strong>B.</strong> 选项内容乙\n</dream_option>\n\n")
        }
    }

    private fun presetWith(scriptJson: String): GenerationPreset = GenerationPreset(
        id = "p", name = "p", providerType = "openai",
        extensions = kotlinx.serialization.json.Json.parseToJsonElement(
            """{"regex_scripts":[$scriptJson]}""",
        ).let { it as kotlinx.serialization.json.JsonObject },
    )

    @Test
    fun `lookahead-guarded rule skips think-less preset history without backtracking`() {
        // Kemini's `Aether思维链转义标签`: on 思客 history without `</think>` the
        // rule can never match, but ICU retried a full-text lookahead at every
        // `<`…`>` pair — quadratic per message, on the compose thread.
        val preset = presetWith(
            """{"scriptName":"Aether思维链转义标签",
                "findRegex":"/<([\\s\\S]*?)>(?=[\\s\\S]*?<\\/think>)/g",
                "replaceString":"$1","placement":[2],"markdownOnly":true}""",
        )
        val message = sikeStyleMessage(80)

        val start = System.nanoTime()
        val result = CharacterRegexApplier.applyForDisplay(
            message, MessageRole.Character, character = null, preset = preset,
        )
        val elapsedMs = (System.nanoTime() - start) / 1_000_000

        assertEquals(message, result)
        assertTrue("display regex took ${elapsedMs}ms for ${message.length} chars", elapsedMs < 2_000)
    }

    @Test
    fun `lookahead-guarded rule still applies when the think tag is present`() {
        val preset = presetWith(
            """{"scriptName":"Aether思维链转义标签",
                "findRegex":"/<([\\s\\S]*?)>(?=[\\s\\S]*?<\\/think>)/g",
                "replaceString":"$1","placement":[2],"markdownOnly":true}""",
        )

        assertEquals(
            "abc</think>",
            CharacterRegexApplier.applyForDisplay(
                "a<b>c</think>", MessageRole.Character, character = null, preset = preset,
            ),
        )
    }

    @Test
    fun `literal-headed rules are skipped when no branch literal is present`() {
        // `润色2` from Kemini plus 思客's option rule: neither `<refine>` nor
        // `<dream_option` appears in this text, so both must no-op.
        val preset = presetWith(
            """{"scriptName":"润色2","findRegex":"/<refine>([\\s\\S]*?)<\\/refine>/g",
                "replaceString":"润色:$1","placement":[2],"markdownOnly":true},
               {"scriptName":"梦境选项框","findRegex":"/<dream_option\\b[^>]*>\\s*([\\s\\S]*?)\\s*<\\/dream_option>/gi",
                "replaceString":"[$1]","placement":[2],"markdownOnly":true}""",
        )
        val message = "一段普通的正文,没有任何标记。".repeat(200)

        val start = System.nanoTime()
        val result = CharacterRegexApplier.applyForDisplay(
            message, MessageRole.Character, character = null, preset = preset,
        )
        val elapsedMs = (System.nanoTime() - start) / 1_000_000

        assertEquals(message, result)
        assertTrue("display regex took ${elapsedMs}ms", elapsedMs < 2_000)
    }

    @Test
    fun `literal-headed rules still apply when their literal is present`() {
        val preset = presetWith(
            """{"scriptName":"润色2","findRegex":"/<refine>([\\s\\S]*?)<\\/refine>/g",
                "replaceString":"润色:$1","placement":[2],"markdownOnly":true}""",
        )

        assertEquals(
            "开头 润色:好的 结尾",
            CharacterRegexApplier.applyForDisplay(
                "开头 <refine>好的</refine> 结尾",
                MessageRole.Character, character = null, preset = preset,
            ),
        )
    }

    @Test
    fun `alternation branches gate only when every branch literal is absent`() {
        // Shape of Kemini's `aether opus正则二`: several literal-headed branches.
        // One branch literal present → the rule must still run and match.
        val preset = presetWith(
            """{"scriptName":"opus","findRegex":"/<Disclaimer>[\\s\\S]*?<\\/Disclaimer>|<正文>|<done>|(.*?<\\/think(ing)?>)/gsi",
                "replaceString":"","placement":[2],"markdownOnly":true}""",
        )

        assertEquals(
            "废话保留下文",
            CharacterRegexApplier.applyForDisplay(
                "<done>废话<正文>保留下文", MessageRole.Character, character = null, preset = preset,
            ),
        )

        val plain = "一段没有任何标记的正文。".repeat(100)
        assertEquals(
            plain,
            CharacterRegexApplier.applyForDisplay(plain, MessageRole.Character, character = null, preset = preset),
        )
    }

    @Test
    fun `alternation inside a required group gates on either branch literal`() {
        // 思客's `思考正则格式化` (Normal phase, runs on every render):
        // `^([\s\S]*\S[\s\S]*)(?:</think>|<dream_plot>…)` burned 1.35s per
        // 11KB message on device ICU when both literals were absent. The gate
        // must treat the inner alternation as OR evidence: skip only when
        // neither literal appears.
        val preset = presetWith(
            """{"scriptName":"思考正则格式化",
                "findRegex":"^(?!<think>)([\\s\\S]*\\S[\\s\\S]*)(?:</think>|(<dream_plot>)(?=\\r?\\n))",
                "replaceString":"<think>\n$1\n</think>\n$2","placement":[2]}""",
        )
        val plain = "他停下了脚步。".repeat(800)

        val start = System.nanoTime()
        val skipped = CharacterRegexApplier.applyForDisplay(
            plain, MessageRole.Character, character = null, preset = preset,
        )
        val elapsedMs = (System.nanoTime() - start) / 1_000_000

        assertEquals(plain, skipped)
        assertTrue("normal regex took ${elapsedMs}ms for ${plain.length} chars", elapsedMs < 2_000)

        // Either literal present → the rule still applies verbatim.
        val withPlot = "正文段落。\n<dream_plot>\n后续"
        assertEquals(
            "<think>\n正文段落。\n\n</think>\n<dream_plot>\n后续",
            CharacterRegexApplier.applyForDisplay(
                withPlot, MessageRole.Character, character = null, preset = preset,
            ),
        )
    }

    @Test
    fun `gate literals honor the case-insensitive flag`() {
        // With /i the gate must not skip a rule whose literal appears in the
        // other case — `contains` has to ignore case exactly like the engine.
        val preset = presetWith(
            """{"scriptName":"upper","findRegex":"/<summary>([\\s\\S]*?)<\\/summary>/gi",
                "replaceString":"S","placement":[2],"markdownOnly":true}""",
        )

        assertEquals(
            "x S y",
            CharacterRegexApplier.applyForDisplay(
                "x <SUMMARY>细</SUMMARY> y", MessageRole.Character, character = null, preset = preset,
            ),
        )
    }

    @Test
    fun `negative lookbehind literals do not gate the rule`() {
        // Shape of Kemini's `aether摘要一` (fixed-width lookbehind so the JVM
        // engine compiles it too): the lookbehind's literal must NOT precede a
        // match, so it must not become the gate — only `<summary>` may. If the
        // lookbehind literal were wrongly gated on, the second assertion would
        // return its input unchanged instead of applying.
        val preset = presetWith(
            """{"scriptName":"摘要","findRegex":"/(?<!<\\/details>)<summary>([\\s\\S]*?)<\\/summary>/gi",
                "replaceString":"SUMMARY","placement":[2],"markdownOnly":true}""",
        )

        // Lookbehind blocks this match; nothing is replaced.
        assertEquals(
            "<details>x</details><summary>细</summary>",
            CharacterRegexApplier.applyForDisplay(
                "<details>x</details><summary>细</summary>",
                MessageRole.Character, character = null, preset = preset,
            ),
        )

        assertEquals(
            "前文 SUMMARY 后文",
            CharacterRegexApplier.applyForDisplay(
                "前文 <summary>细</summary> 后文", MessageRole.Character, character = null, preset = preset,
            ),
        )

        val plain = "没有摘要的正文。".repeat(100)
        assertEquals(
            plain,
            CharacterRegexApplier.applyForDisplay(plain, MessageRole.Character, character = null, preset = preset),
        )
    }

    @Test
    fun `hex escaped literals still gate and apply`() {
        val preset = presetWith(
            """{"scriptName":"hex","findRegex":"/\\x41BC/g","replaceString":"X","placement":[2]}""",
        )
        // The gate must decode \x41 to "A" instead of demanding the bogus "41BC".
        assertEquals(
            "X",
            CharacterRegexApplier.applyForDisplay("ABC", MessageRole.Character, character = null, preset = preset),
        )
    }

    @Test
    fun `unicode escapes are decoded into gate literals`() {
        val preset = presetWith(
            """{"scriptName":"unicode","findRegex":"/\\u4e2d/g","replaceString":"Z","placement":[2]}""",
        )
        // A single decoded character proves no run, so the gate must stand down
        // rather than look for the literal "4e2d".
        assertEquals(
            "Z文",
            CharacterRegexApplier.applyForDisplay("中文", MessageRole.Character, character = null, preset = preset),
        )
    }

    @Test
    fun `top-level alternation with an uncovered branch disables the literal gate`() {
        val preset = presetWith(
            """{"scriptName":"alt","findRegex":"/\\d+|foobar/g","replaceString":"N","placement":[2]}""",
        )
        // `\d+` proves no literal; a union over the other branch would have
        // skipped this digit-only match.
        assertEquals(
            "N",
            CharacterRegexApplier.applyForDisplay("123", MessageRole.Character, character = null, preset = preset),
        )
    }

    @Test
    fun `brace quantifier after a literal does not hide the rule`() {
        val preset = presetWith(
            """{"scriptName":"brace","findRegex":"/ab{0}c/g","replaceString":"X","placement":[2]}""",
        )
        // `ab{0}c` matches "ac"; the old collector proved the bogus run "ab".
        assertEquals(
            "X",
            CharacterRegexApplier.applyForDisplay("ac", MessageRole.Character, character = null, preset = preset),
        )
    }

    @Test
    fun `group brace quantifier with zero minimum does not force literals`() {
        val preset = presetWith(
            """{"scriptName":"opt","findRegex":"/(?:<hr>){0,1}\\d+/g","replaceString":"N","placement":[2]}""",
        )
        // The optional group must contribute no required literal.
        assertEquals(
            "N",
            CharacterRegexApplier.applyForDisplay("123", MessageRole.Character, character = null, preset = preset),
        )
    }

    @Test
    fun `named backreference escape does not become a literal`() {
        val preset = presetWith(
            """{"scriptName":"backref","findRegex":"/(?<n>q)\\k<n>/g","replaceString":"X","placement":[2]}""",
        )
        // `\k<n>` references the capture; it must not prove the literal "<n>".
        assertEquals(
            "X",
            CharacterRegexApplier.applyForDisplay("qq", MessageRole.Character, character = null, preset = preset),
        )
    }

    @Test
    fun `system narrator text uses slash command placement`() {
        val preset = presetWith(
            """{"scriptName":"slash","findRegex":"/<cmd>/g","replaceString":"CMD","placement":[3]}""",
        )
        assertEquals(
            "CMD 叙事文本",
            CharacterRegexApplier.applyForDisplay("<cmd> 叙事文本", MessageRole.System, character = null, preset = preset),
        )
        // placement 3 is slash-command/narrator output, not user input.
        assertEquals(
            "<cmd> 用户输入",
            CharacterRegexApplier.applyForDisplay("<cmd> 用户输入", MessageRole.User, character = null, preset = preset),
        )
    }

    @Test
    fun `unquantified escape classes and backrefs do not glue adjacent literals`() {
        val spacePreset = presetWith(
            """{"scriptName":"space","findRegex":"/foo\\sbar/g","replaceString":"OK","placement":[2]}""",
        )
        assertEquals(
            "OK",
            CharacterRegexApplier.applyForDisplay("foo bar", MessageRole.Character, character = null, preset = spacePreset),
        )

        val digitPreset = presetWith(
            """{"scriptName":"digit","findRegex":"/a\\db/g","replaceString":"OK","placement":[2]}""",
        )
        assertEquals(
            "OK",
            CharacterRegexApplier.applyForDisplay("a5b", MessageRole.Character, character = null, preset = digitPreset),
        )

        val backrefPreset = presetWith(
            """{"scriptName":"backref","findRegex":"/(?<n>q)a\\k<n>b/g","replaceString":"OK","placement":[2]}""",
        )
        assertEquals(
            "OK",
            CharacterRegexApplier.applyForDisplay("qaqb", MessageRole.Character, character = null, preset = backrefPreset),
        )
    }

    @Test
    fun `brace quantifier after multi-char literal run drops only the quantified char`() {
        val preset = presetWith(
            """{"scriptName":"brace-run","findRegex":"/abc{0}d/g","replaceString":"X","placement":[2]}""",
        )
        assertEquals(
            "X",
            CharacterRegexApplier.applyForDisplay("abd", MessageRole.Character, character = null, preset = preset),
        )
    }

    @Test
    fun `octal escape does not produce false-negative literal skips on JVM regex engine`() {
        val preset = presetWith(
            """{"scriptName":"octal","findRegex":"/a\\0101b/g","replaceString":"X","placement":[2]}""",
        )
        assertEquals(
            "X",
            CharacterRegexApplier.applyForDisplay("aAb", MessageRole.Character, character = null, preset = preset),
        )
    }
}
