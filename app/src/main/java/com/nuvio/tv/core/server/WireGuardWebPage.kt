package com.nuvio.tv.core.server

import android.content.Context
import com.nuvio.tv.R
import com.nuvio.tv.core.util.withAppLocale

internal object WireGuardWebPage {

    fun html(baseContext: Context, postPath: String): String {
        val context = baseContext.withAppLocale()
        val appName = context.getString(R.string.app_name).html()
        val title = context.getString(R.string.web_wireguard_title).html()
        val subtitle = context.getString(R.string.web_wireguard_subtitle).html()
        val choose = context.getString(R.string.web_wireguard_choose).html()
        val send = context.getString(R.string.web_wireguard_send).html()
        val placeholder = context.getString(R.string.web_wireguard_placeholder).html()
        val sending = context.getString(R.string.web_wireguard_sending).js()
        val saved = context.getString(R.string.web_wireguard_saved).js()
        val connectionError = context.getString(R.string.web_wireguard_connection_error).js()

        return """
<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1.0, user-scalable=no">
<meta name="referrer" content="no-referrer">
<title>$appName - $title</title>
<style>
  * { margin: 0; padding: 0; box-sizing: border-box; -webkit-tap-highlight-color: transparent; }
  body { font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, sans-serif; background: #000; color: #fff; min-height: 100vh; line-height: 1.5; }
  .page { max-width: 600px; margin: 0 auto; padding: 0 1.5rem 6rem; }
  .header { text-align: center; padding: 3rem 0 2.5rem; border-bottom: 1px solid rgba(255,255,255,0.06); margin-bottom: 2rem; }
  .header-logo { height: 40px; width: auto; margin-bottom: 0.5rem; filter: brightness(0) invert(1); opacity: 0.9; }
  .header p { font-size: 0.875rem; font-weight: 300; color: rgba(255,255,255,0.42); letter-spacing: 0.02em; }
  .intro-copy { color: rgba(255,255,255,0.44); font-size: 0.875rem; font-weight: 300; margin-bottom: 1.25rem; }
  textarea { width: 100%; min-height: 220px; background: rgba(255,255,255,0.04); border: 1px solid rgba(255,255,255,0.14); border-radius: 12px; color: #fff; padding: 0.875rem; font-family: ui-monospace, Menlo, Consolas, monospace; font-size: 0.8rem; resize: vertical; }
  textarea:focus { outline: none; border-color: rgba(255,255,255,0.4); }
  .actions { display: flex; gap: 0.75rem; margin-top: 1.25rem; }
  .btn { display: inline-flex; align-items: center; justify-content: center; flex: 1; background: transparent; border: 1px solid rgba(255,255,255,0.2); border-radius: 100px; padding: 0.875rem 1.3rem; color: #fff; font-family: inherit; font-size: 0.875rem; font-weight: 500; cursor: pointer; transition: all 0.25s ease; white-space: nowrap; }
  .btn:hover, .btn.primary { background: #fff; color: #000; border-color: #fff; }
  input[type=file] { display: none; }
  .status { color: rgba(135,239,172,0.95); font-size: 0.875rem; font-weight: 300; min-height: 24px; margin-top: 1rem; text-align: center; }
  .status.error { color: rgba(207,102,121,0.9); }
  @media (max-width: 480px) { .page { padding: 0 1rem 5rem; } .header { padding: 2rem 0; } .header-logo { height: 32px; } }
</style>
</head>
<body>
<div class="page">
  <div class="header">
    <img src="/logo.png" alt="$appName" class="header-logo">
    <p>$title</p>
  </div>
  <div class="intro-copy">$subtitle</div>
  <textarea id="config" spellcheck="false" autocapitalize="off" autocomplete="off" placeholder="$placeholder"></textarea>
  <div class="actions">
    <label class="btn" for="file">$choose</label>
    <button class="btn primary" id="send" type="button">$send</button>
  </div>
  <input id="file" type="file" accept=".conf,text/plain">
  <div class="status" id="status"></div>
</div>
<script>
const area=document.getElementById('config');
const file=document.getElementById('file');
const statusBox=document.getElementById('status');
function show(text,failed){statusBox.textContent=text;statusBox.className=failed?'status error':'status'}
file.addEventListener('change',async()=>{
  const f=file.files[0];
  if(!f)return;
  area.value=await f.text();
  file.value='';
});
document.getElementById('send').addEventListener('click',async()=>{
  if(!area.value.trim())return;
  show($sending,false);
  try{
    const response=await fetch(${postPath.js()},{method:'POST',headers:{'Content-Type':'text/plain; charset=utf-8'},body:area.value});
    const answer=await response.json().catch(()=>({}));
    if(response.ok){area.value='';show($saved,false)}else{show(answer.error||$connectionError,true)}
  }catch(e){show($connectionError,true)}
});
</script>
</body>
</html>
""".trimIndent()
    }

    private fun String.html(): String = replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun String.js(): String = buildString {
        append('"')
        this@js.forEach { char ->
            when (char) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '<' -> append("\\u003c")
                else -> append(char)
            }
        }
        append('"')
    }
}
