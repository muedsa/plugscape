package com.muedsa.plugscape.plugin.runtime

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import java.util.IdentityHashMap
import kotlin.coroutines.CoroutineContext

internal class NativeDom {
    private val lock = Mutex()
    private val documents = mutableMapOf<Int, OpenDocument>()
    private var nextDocument = 1

    suspend fun call(operation: String, args: List<Any?>): Any? {
        val context = currentCoroutineContext()
        return domErrors {
            when (operation) {
                "cleanTextBatch" -> cleanText(args.firstOrNull().nativeBatch(), options(args.getOrNull(1)), context)
                "parse" -> lock.withLock {
                    open(parse(args.firstOrNull(), options(args.getOrNull(1))))
                }
                "extract" -> lock.withLock {
                    val document = parse(args.firstOrNull(), options(args.getOrNull(2)))
                    Extraction(context).queries(document, args.getOrNull(1).nativeObject("queries"))
                }
                else -> lock.withLock { documentCall(operation, args, context) }
            }
        }
    }

    /** 片段只在本次调用内使用，不占用可持久操作的文档或节点句柄。 */
    private fun cleanText(inputs: List<Any?>, options: NativeObject, context: CoroutineContext): List<String> {
        val strip = options.optionalBoolean("stripTags", true)
        val decode = options.optionalBoolean("decodeEntities", true)
        val normalize = options.optionalBoolean("normalizeWhitespace", true)
        val trim = options.optionalBoolean("trim", true)
        var remaining = NATIVE_BYTES_LIMIT
        return inputs.map { item ->
            context.ensureActive()
            val raw = item.nativeString("text")
            val text = when {
                strip && '<' in raw -> {
                    // Jsoup 会自动解码一次实体。需要原文时先保护 &，不要把 &lt;...&gt; 二次当成标签。
                    val body = Jsoup.parseBodyFragment(if (decode) raw else raw.replace("&", "&amp;")).body()
                    body.select("script,style").remove()
                    body.wholeText()
                }
                decode && '&' in raw -> Parser.unescapeEntities(raw, false)
                else -> raw
            }
            // wholeText 保留 br 换行和原有空白，空白折叠和去首尾空格可以分别关闭。
            val spaced = if (normalize) whitespace.replace(text, " ") else text
            val result = if (trim) spaced.trim { it.isWhitespace() || it == '\uFEFF' } else spaced
            if (result.length > remaining) nativeLimit("文本清洗结果超过 8 MiB")
            remaining -= result.length
            result
        }
    }

    /** HTTP 入口仍持有原始正文，直接在宿主解析并复用文档操作。 */
    suspend fun fromResponse(
        body: ByteArray,
        parserOptions: Any?,
        finalUrl: String,
        headerEncoding: String?,
        queries: Any?,
    ): Any {
        val context = currentCoroutineContext()
        return domErrors {
            lock.withLock {
                val options = options(parserOptions)
                val document = parse(body, options, finalUrl, headerEncoding)
                if (queries == null) open(document)
                else Extraction(context).queries(document, queries.nativeObject("queries"))
            }
        }
    }

    private fun documentCall(operation: String, args: List<Any?>, context: CoroutineContext): Any? {
        val id = args.firstOrNull().nativeInt("文档", 1..Int.MAX_VALUE)
        if (operation == "close") {
            documents.remove(id)
            return null
        }
        val document = documents[id] ?: nativeArgument("文档已关闭")
        val node = document.nodes[args.getOrNull(1).nativeInt("节点", 0..Int.MAX_VALUE)]
            ?: nativeArgument("节点不存在")
        return when (operation) {
            "select" -> selected(node, args.getOrNull(2), args.getOrNull(3)).map(document::retain)
            "children" -> {
                val css = args.getOrNull(2)?.let(::selector)
                node.children().asSequence().filter { css == null || it.`is`(css) }.map(document::retain).toList()
            }
            "move" -> when (args.getOrNull(2)) {
                "parent" -> node.parent()
                "nextElementSibling" -> node.nextElementSibling()
                "previousElementSibling" -> node.previousElementSibling()
                else -> nativeArgument("不支持的节点关系")
            }?.let(document::retain)
            "read" -> Extraction(context).fields(node, args.getOrNull(2).nativeObject("fields"))
            "extractFromNode" -> Extraction(context).queries(node, args.getOrNull(2).nativeObject("queries"))
            else -> throw NativeCallError("UNIMPLEMENTED", "未知的 DOM 方法")
        }
    }

    private fun parse(
        source: Any?, options: NativeObject, defaultBase: String = "", headerEncoding: String? = null,
    ): Document {
        val base = options["baseUrl"]?.nativeString("baseUrl") ?: defaultBase
        val parser = when (options["mode"]) {
            null, "html" -> Parser.htmlParser()
            "xml" -> Parser.xmlParser()
            else -> nativeArgument("DOM mode 应为 html 或 xml")
        }
        return if (source is ByteArray) {
            val encoding = options["charset"]
            val charset = if (encoding == null || encoding == "auto") NativeBinary.detectedEncoding(source, headerEncoding)
            else NativeBinary.textCharset(encoding).name()
            Jsoup.parse(source.inputStream(), charset, base, parser)
        } else {
            Jsoup.parse(source.nativeString("source"), base, parser)
        }
    }

    private fun open(document: Document): NativeObject {
        if (documents.size >= 8) nativeLimit("当前会话打开的 DOM 文档超过 8 个")
        val id = nextDocument++
        documents[id] = OpenDocument(document)
        return mapOf("id" to id, "baseUrl" to document.baseUri())
    }

    private class OpenDocument(root: Document) {
        val nodes = mutableMapOf<Int, Element>(0 to root)
        private val ids = IdentityHashMap<Element, Int>().apply { put(root, 0) }

        fun retain(node: Element): Int {
            ids[node]?.let { return it }
            if (nodes.size >= DOM_ROWS_LIMIT) nativeLimit("DOM 文档持有过多节点")
            val id = nodes.size
            ids[node] = id
            nodes[id] = node
            return id
        }
    }

    private class Extraction(private val context: CoroutineContext) {
        private var rows = 0
        private var characters = 0

        fun queries(node: Element, queries: NativeObject): NativeObject = queries.mapValues { (_, raw) ->
            val query = raw.nativeObject("query")
            val fields = options(query["fields"])
            val lists = options(query["lists"])
            if (fields.keys.any(lists::containsKey)) nativeArgument("DOM 字段名与子列表名重复")
            selected(node, query["select"], query["limit"]).map { selected ->
                context.ensureActive()
                if (++rows > DOM_ROWS_LIMIT) nativeLimit("DOM 提取结果超过 $DOM_ROWS_LIMIT 行")
                fields(selected, fields) + queries(selected, lists)
            }
        }

        fun fields(node: Element, fields: NativeObject): NativeObject = fields.mapValues { (_, raw) ->
            context.ensureActive()
            val field = raw.nativeObject("field")
            val css = field["select"]
            val selected: Element? = if (css == null) node else node.selectFirst(selector(css))
            val value = selected?.let { read(it, field) }
            if (value != null) {
                if (value.length > NATIVE_BYTES_LIMIT - characters) nativeLimit("DOM 提取文本过大")
                characters += value.length
            }
            value
        }

        private fun read(node: Element, field: NativeObject): String? = when (field["read"]) {
            "text" -> node.text()
            "ownText" -> node.ownText()
            "innerHtml" -> node.html()
            "outerHtml" -> node.outerHtml()
            "data" -> node.data()
            "attr", "absUrl" -> {
                val attrs = field["attr"].let { if (it is List<*>) it else listOf(it) }
                attrs.firstNotNullOfOrNull { attribute ->
                    val name = attribute.nativeString("attr")
                    if (field["read"] == "absUrl") node.absUrl(name).takeIf(String::isNotEmpty)
                    else node.attr(name).takeIf(String::isNotEmpty)
                }
            }
            else -> nativeArgument("不支持的 DOM 字段读取方式")
        }
    }

    private companion object {
        const val DOM_ROWS_LIMIT = 4096
        val whitespace = Regex("[\\s\\p{Z}\\uFEFF]+")

        fun options(value: Any?): NativeObject = value?.nativeObject("options") ?: emptyMap()

        fun selector(value: Any?): String = value.nativeString("select").also {
            if (it.isBlank() || it.length > 2048) nativeArgument("CSS 选择器应为 1 到 2048 个字符")
        }

        fun selected(node: Element, css: Any?, limit: Any?): List<Element> {
            val selector = selector(css)
            val requested = limit?.nativeInt("limit", 0..DOM_ROWS_LIMIT)
            if (requested == 0) return emptyList()
            if (requested == 1) return listOfNotNull(node.selectFirst(selector))
            val selected = node.select(selector)
            if (requested != null) return selected.take(requested)
            if (selected.size > DOM_ROWS_LIMIT) nativeLimit("选择结果超过 $DOM_ROWS_LIMIT 个节点")
            return selected
        }

        inline fun <T> domErrors(block: () -> T): T = try {
            block()
        } catch (_: IllegalArgumentException) {
            nativeArgument("DOM 选项或 CSS 选择器无效")
        } catch (_: java.io.IOException) {
            throw NativeCallError("PARSE", "无法解析文档")
        }
    }
}
