package com.muedsa.plugscape.search

/** 静态表单只提交关键词。让浏览器沿用扫码 URL 提交，页面无需加载外部资源。 */
internal fun searchFormPage(hint: String? = null): String = searchPage(
    title = "在电视上搜索",
    content = """
        <form method="post" accept-charset="UTF-8">
          <label for="keyword">搜索关键词</label>
          ${hint?.let { "<p role=\"alert\">$it</p>" }.orEmpty()}
          <input id="keyword" name="keyword" type="search" enterkeyhint="search"
                 autocomplete="off" maxlength="$MAX_KEYWORD_LENGTH" required>
          <button type="submit">发送到电视</button>
        </form>
    """.trimIndent(),
)

internal fun searchSentPage(): String = searchPage(
    title = "已发送到电视",
    content = "<p>请在电视上查看搜索结果。</p>",
)

private fun searchPage(title: String, content: String): String = """
    <!doctype html>
    <html lang="zh-CN">
    <head>
      <meta charset="utf-8">
      <meta name="viewport" content="width=device-width, initial-scale=1">
      <title>$title · Plugscape</title>
      <style>
        :root { color-scheme: light dark; font: 16px system-ui, sans-serif; }
        body { margin: 0; }
        main { max-width: 28rem; margin: auto; padding: 3rem 1.25rem; }
        h1 { margin: 0 0 1.5rem; font-size: 1.75rem; }
        p { line-height: 1.5; }
        form { display: grid; gap: .75rem; }
        input, button { box-sizing: border-box; min-height: 3rem; padding: .65rem 1rem;
                        border-radius: .75rem; font: inherit; }
        input { min-width: 0; border: 1px solid GrayText; color: FieldText; background: Field; }
        button { border: 0; background: #405f91; color: white; font-weight: 600; }
        [role="alert"] { margin: 0; }
      </style>
    </head>
    <body>
      <main>
        <h1>$title</h1>
        $content
      </main>
    </body>
    </html>
""".trimIndent()
