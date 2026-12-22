package com.gemini.hw.core

import com.gemini.hw.core.auth.AuthRepository
import com.gemini.hw.core.network.GeminiWebClient
import org.junit.Assert.*
import org.junit.Test

class GeminiWebClientTest {

    @Test
    fun testTokenExtractionFromHtml() {
        val sampleHtml = """
            <!doctype html><html><head>
            <script>window.WIZ_global_data = {
                "thykhd":"AFWLbD12345mocktoken",
                "FdrFJe":"-1012832322517013405",
                "cfb2h":"boq_gemini-web-uiserver_20261020.01_p0"
            };</script>
            </head><body></body></html>
        """.trimIndent()

        val authRepo = MockAuthRepository()
        val client = GeminiWebClient(authRepo)

        client.extractTokensFromHtml(sampleHtml)

        assertEquals("AFWLbD12345mocktoken", client.cachedSnlm0e)
        assertEquals("-1012832322517013405", client.cachedFdrFJe)
        assertEquals("boq_gemini-web-uiserver_20261020.01_p0", client.cachedBuildLabel)
    }

    @Test
    fun testRpcModelParsing() {
        val authRepo = MockAuthRepository()
        val client = GeminiWebClient(authRepo)

        val rpcLine = """[["wrb.fr","otAQ7b","[6,null,false,null,null,null,false,null,null,null,null,null,false,false,1016,[[\"cf41b0e0dd7d53e5\",\"Flash-Lite\",\"Самые быстрые ответы\",[2,140],1,null,[],false,\"\",1,\"Flash-Lite\",\"3.5 Flash-Lite\",\"Самые быстрые ответы\",null,null,false,\"\",6,null,\"3.5 Flash-Lite\"]]]"]]"""
        val models = client.parseModelsFromRpcResponse(rpcLine)

        assertEquals(1, models.size)
        assertEquals("cf41b0e0dd7d53e5", models[0].id)
        assertEquals("3.5 Flash-Lite", models[0].displayName)
        assertEquals("Самые быстрые ответы", models[0].description)
    }

    @Test
    fun testConversationsParsing() {
        val authRepo = MockAuthRepository()
        val client = GeminiWebClient(authRepo)

        val sampleBody = """[["wrb.fr","MaZiqc","[[[\"c_1a2b3c4d\",\"Чат по разработке\"],[\"c_9e8f7a6b\",\"Написание статьи\"]]]"]]"""
        val convos = client.parseConversationsFromBody(sampleBody)

        assertEquals(2, convos.size)
        assertEquals("c_1a2b3c4d", convos[0].id)
        assertEquals("Чат по разработке", convos[0].title)
        assertEquals("c_9e8f7a6b", convos[1].id)
        assertEquals("Написание статьи", convos[1].title)
    }

    @Test
    fun testGemsParsing() {
        val authRepo = MockAuthRepository()
        val client = GeminiWebClient(authRepo)

        val sampleBody = """[["wrb.fr","CNgdBe","[null,null,[[\"productivity-helper\",[\"Productivity planner\",\"Stay on top of your work.\"]]]]"]]"""
        val gems = client.parseGemsFromBody(sampleBody)

        assertEquals(1, gems.size)
        assertEquals("productivity-helper", gems[0].id)
        assertEquals("Productivity planner", gems[0].name)
        assertEquals("Stay on top of your work.", gems[0].description)
    }

    @Test
    fun testNotebooksParsing() {
        val authRepo = MockAuthRepository()
        val client = GeminiWebClient(authRepo)

        val sampleBody = """[["wrb.fr","wXbhsf","[[[\"Research Notebook\",[\"doc1\",\"doc2\"],\"nb_123\"]]]"]]"""
        val notebooks = client.parseNotebooksFromBody(sampleBody)

        assertEquals(1, notebooks.size)
        assertEquals("nb_123", notebooks[0].id)
        assertEquals("Research Notebook", notebooks[0].title)
        assertEquals("Источников: 2", notebooks[0].content)
    }

    @Test
    fun testNotebooksGraphQLParsing() {
        val authRepo = MockAuthRepository()
        val client = GeminiWebClient(authRepo)

        val sampleGraphQL = """)]}'
[{
  "data": {
    "viewer": {
      "rpcs": {
        "listNotebooks": {
          "notebooks": [{
            "id": "notebooks/nb_1",
            "displayName": "китай 2026",
            "createTime": "2026-09-29T14:20:39.208434Z",
            "sourceCount": 2.0
          }, {
            "id": "notebooks/nb_2",
            "displayName": "taobao идеи",
            "createTime": "2026-09-22T13:44:18.090680Z",
            "sourceCount": 0.0
          }]
        }
      }
    }
  }
}]"""
        val notebooks = client.parseNotebooksFromGraphQL(sampleGraphQL)

        assertEquals(2, notebooks.size)
        assertEquals("notebooks/nb_1", notebooks[0].id)
        assertEquals("китай 2026", notebooks[0].title)
        assertEquals("Источников: 2", notebooks[0].content)
        assertEquals("notebooks/nb_2", notebooks[1].id)
        assertEquals("taobao идеи", notebooks[1].title)
        assertEquals("", notebooks[1].content)
    }

    @Test
    fun testMessagesParsing() {
        val authRepo = MockAuthRepository()
        val client = GeminiWebClient(authRepo)

        val sampleBody = """[["wrb.fr","hNvQHb","[[[[\"t_1\",\"turn_1\"],null,[\"Привет Gemini\"],[[[\"rc_1\",[\"Привет! Чем помочь?\"]]]]]]]"]]"""
        val messages = client.parseMessagesFromBody(sampleBody, "c_test")

        assertEquals(2, messages.size)
        assertEquals("Привет Gemini", messages[0].text)
        assertEquals(com.gemini.hw.core.model.MessageRole.USER, messages[0].role)
        assertEquals("Привет! Чем помочь?", messages[1].text)
        assertEquals(com.gemini.hw.core.model.MessageRole.MODEL, messages[1].role)
    }

    @Test
    fun testSanitizeModelTextRemovesImmersiveChip() {
        val raw = "Презентация готова!\n\nhttp://googleusercontent.com/immersive_entry_chip/0\n\nПосмотрите слайды."
        val cleaned = GeminiWebClient.sanitizeModelText(raw)
        assertFalse(cleaned.contains("immersive_entry_chip"))
        assertEquals("Презентация готова!\n\nПосмотрите слайды.", cleaned)
    }

    @Test
    fun testExtractToolCodeBlocksMovesPythonAndStdoutToThoughts() {
        val raw = """```python?code_reference&code_event_index=1
steps = 1350 * 5
print(steps)
```

```text?code_stdout&code_event_index=1
6750
```

TL;DR: Примерно 6 750 шагов."""
        val (cleanText, combinedThoughts) = GeminiWebClient.extractToolCodeBlocks(raw, "Думаю...")
        assertEquals("TL;DR: Примерно 6 750 шагов.", cleanText)
        assertNotNull(combinedThoughts)
        assertTrue(combinedThoughts!!.contains("Думаю..."))
        assertTrue(combinedThoughts.contains("python?code_reference"))
        assertTrue(combinedThoughts.contains("6750"))
    }

    @Test
    fun testSanitizeModelTextRemovesVideoAndImagePlaceholders() {
        val raw = "Ваше видео готово!\n\nhttp://googleusercontent.com/generated_video_content/9484193722921855608\nhttp://googleusercontent.com/image_generation_content/1_1177"
        val cleaned = GeminiWebClient.sanitizeModelText(raw)
        assertEquals("Ваше видео готово!", cleaned)
    }

    @Test
    fun testParseTaskConversationFromMaZiqc() {
        val authRepo = MockAuthRepository()
        val client = GeminiWebClient(authRepo)
        val inner = """[null,null,[["c_f14e34f893ee41b9","тикет в IONOS",false,null,null,[1797962062,0],[null,1],null,null,null,null,null,null,null,null,null,null,null,null,true,null,"v1/default/remy_actor_gemini_app/uuid-1",3,6,4]]]"""
        val escaped = inner.replace("\"", "\\\"")
        val body = """[["wrb.fr","MaZiqc","$escaped"]]"""
        val (convos, _) = client.parseConversationsWithToken(body)
        assertEquals(1, convos.size)
        assertEquals("c_f14e34f893ee41b9", convos[0].id)
        assertTrue(convos[0].isTask)
        assertTrue(convos[0].isUnread)
    }

    @Test
    fun testExtractCandidateMediaParsesVeoVideo() {
        val candJson = """["rc_1",["Ваше видео готово!"],null,null,null,null,null,null,null,null,null,null,[{"60":[[[[[null,null,"video.mp4",null,null,null,null,["https://lh3.googleusercontent.com/gg/poster","https://contribution.usercontent.google.com/download?c=vid123"],null,null,null,"video/mp4"]]]]]}]]"""
        val media = GeminiWebClient.extractCandidateMedia(org.json.JSONArray(candJson))
        assertEquals(1, media.size)
        assertTrue(media[0].isVideo)
        assertEquals("video.mp4", media[0].name)
        assertEquals("video/mp4", media[0].mimeType)
        assertEquals("https://lh3.googleusercontent.com/gg/poster", media[0].previewUrl)
        assertEquals("https://contribution.usercontent.google.com/download?c=vid123", media[0].downloadUrl)
    }

    @Test
    fun testExtractCanvasDocumentSupportsMarkdownSlot4AndHtmlSlot19() {
        val mdCand = """["rc_1",["Готово"],null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,[["doc_1",null,"Обогащенный реестр физлиц",null,"# Реестр\n| № | ФИО |\n|---|---|\n| 1 | Иванов |"]]]"""
        val doc = GeminiWebClient.extractCanvasDocument(org.json.JSONArray(mdCand), "fallback")
        assertNotNull(doc)
        assertEquals("Обогащенный реестр физлиц", doc!!.title)
        assertEquals("markdown", doc.language)
        assertTrue(doc.content.contains("Иванов"))
    }
}

class MockAuthRepository : AuthRepository(null) {
    private var token: String? = null

    override fun saveSnlm0eToken(token: String) {
        this.token = token
    }

    override fun getSnlm0eToken(): String? = token

    override fun hasValidSession(): Boolean = true

    override fun getCookieString(): String = "__Secure-1PSID=test_cookie"
}
