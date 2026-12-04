package com.muedsa.plugscape.input

/** 网页自包含。保持连接并跟随 TV 焦点，中文输入法组词完成后才发送。 */
internal val phoneTextInputPage = """
    <!doctype html>
    <html lang="zh-CN">
    <head>
      <meta charset="utf-8">
      <meta name="viewport" content="width=device-width, initial-scale=1">
      <title>电视输入 · Plugscape</title>
      <style>
        :root { color-scheme: light dark; font: 16px system-ui, sans-serif; }
        body { margin: 0; }
        main { max-width: 28rem; margin: auto; padding: 3rem 1.25rem; }
        h1 { margin: 0 0 1.25rem; font-size: 1.75rem; }
        p { line-height: 1.5; }
        label { display: block; margin-bottom: .6rem; }
        input, textarea { box-sizing: border-box; width: 100%; min-height: 3rem; padding: .65rem 1rem;
                          border: 1px solid GrayText; border-radius: .75rem; font: inherit;
                          color: FieldText; background: Field; }
        [hidden] { display: none; }
      </style>
    </head>
    <body>
      <main>
        <h1>电视输入</h1>
        <p id="status" role="status">正在连接电视…</p>
        <label id="label" for="line" hidden></label>
        <input id="line" type="text" autocomplete="off" maxlength="$MAX_PHONE_TEXT_LENGTH" disabled hidden>
        <textarea id="lines" rows="5" autocomplete="off" maxlength="$MAX_PHONE_TEXT_LENGTH" disabled hidden></textarea>
      </main>
      <script>
        const statusLabel = document.getElementById('status');
        const label = document.getElementById('label');
        const line = document.getElementById('line');
        const lines = document.getElementById('lines');
        const endpoint = new URL(location.href);
        endpoint.protocol = location.protocol === 'https:' ? 'wss:' : 'ws:';
        endpoint.pathname += '/input';
        endpoint.search = '';
        endpoint.hash = '';
        let socket;
        let field;
        let editor;
        let composingId = null;

        function display(target) {
          field = target;
          const next = target ? (target.singleLine ? line : lines) : null;
          for (const input of [line, lines]) {
            if (input !== next) input.value = '';
            input.disabled = input !== next;
            input.hidden = input !== next;
          }
          editor = next;
          label.hidden = !field;
          if (!field) return;
          label.htmlFor = editor.id;
          label.textContent = field.label;
          if (editor === line) line.type = field.value === null ? 'password' : 'text';
          editor.inputMode = field.inputMode;
          editor.value = field.value ?? '';
        }

        function send(input) {
          if (field && editor === input && socket?.readyState === WebSocket.OPEN) {
            socket.send(JSON.stringify({id: field.id, value: input.value}));
          }
        }

        for (const input of [line, lines]) {
          input.addEventListener('compositionstart', () => { composingId = field?.id ?? null; });
          input.addEventListener('compositionend', () => {
            const id = composingId;
            composingId = null;
            if (id !== null && id === field?.id) send(input);
            else if (input === editor) input.value = field?.value ?? '';
          });
          input.addEventListener('input', event => {
            if (!event.isComposing && composingId === null) send(input);
          });
        }

        function connect() {
          socket = new WebSocket(endpoint);
          socket.addEventListener('message', event => {
            const next = JSON.parse(event.data).field;
            display(next);
            statusLabel.textContent = next ? '输入会实时发送到电视。' : '已连接。请聚焦电视上的文本框。';
          });
          socket.addEventListener('close', () => {
            composingId = null;
            display(null);
            statusLabel.textContent = '连接中断，正在尝试重新连接…';
            setTimeout(connect, 1500);
          });
        }

        connect();
      </script>
    </body>
    </html>
""".trimIndent()
