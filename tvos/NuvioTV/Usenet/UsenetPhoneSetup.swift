import Foundation
import Network
import NuvioShared
import SwiftUI

/// "Set up from phone": a page served by the TV on the local network, where providers and indexers
/// are added, edited and tested with the phone's keyboard. The link carries a random token; the
/// server stops when the QR screen closes. Saved passwords and API keys never go to the phone.
@MainActor
final class UsenetPhoneServer: ObservableObject {
    @Published private(set) var url: String?
    @Published private(set) var lastSaved: String?
    @Published private(set) var failure: String?

    private var listener: NWListener?
    private let token = (0..<16).map { _ in String(format: "%02x", UInt8.random(in: 0...255)) }.joined()
    private let usenet: UsenetManager
    private let profileIndex: Int32
    private let currentProfile: () -> Int32

    init(usenet: UsenetManager, profileIndex: Int32, currentProfile: @escaping () -> Int32) {
        self.usenet = usenet
        self.profileIndex = profileIndex
        self.currentProfile = currentProfile
    }

    func start() {
        guard listener == nil else { return }
        do {
            let listener = try NWListener(using: .tcp, on: .any)
            listener.newConnectionHandler = { [weak self] connection in
                Task { @MainActor in self?.handle(connection) }
            }
            listener.stateUpdateHandler = { [weak self] state in
                Task { @MainActor in
                    guard let self else { return }
                    switch state {
                    case .ready:
                        if let port = listener.port?.rawValue, let address = Self.localAddress() {
                            self.url = "http://\(address):\(port)/usenet?token=\(self.token)"
                        } else {
                            self.failure = "No network address. Connect the Apple TV to your network."
                        }
                    case .failed:
                        self.failure = "The setup page couldn't start."
                    default: break
                    }
                }
            }
            listener.start(queue: .main)
            self.listener = listener
        } catch {
            failure = "The setup page couldn't start."
        }
    }

    func stop() {
        listener?.cancel()
        listener = nil
        url = nil
    }

    /// The Apple TV's IPv4 address on Wi-Fi or Ethernet.
    static func localAddress() -> String? {
        var pointer: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&pointer) == 0, let first = pointer else { return nil }
        defer { freeifaddrs(pointer) }
        var candidates: [(String, String)] = []
        for item in sequence(first: first, next: { $0.pointee.ifa_next }) {
            let flags = Int32(item.pointee.ifa_flags)
            guard let address = item.pointee.ifa_addr, address.pointee.sa_family == UInt8(AF_INET),
                  flags & IFF_UP != 0, flags & IFF_LOOPBACK == 0 else { continue }
            var host = [CChar](repeating: 0, count: Int(NI_MAXHOST))
            if getnameinfo(address, socklen_t(address.pointee.sa_len), &host, socklen_t(host.count), nil, 0, NI_NUMERICHOST) == 0 {
                candidates.append((String(cString: item.pointee.ifa_name), String(cString: host)))
            }
        }
        return (candidates.first { $0.0.hasPrefix("en") } ?? candidates.first)?.1
    }

    // MARK: HTTP

    private func handle(_ connection: NWConnection) {
        connection.start(queue: .main)
        receive(connection, buffer: Data())
    }

    private func receive(_ connection: NWConnection, buffer: Data) {
        connection.receive(minimumIncompleteLength: 1, maximumLength: 65536) { [weak self] data, _, complete, error in
            Task { @MainActor in
                guard let self else { connection.cancel(); return }
                var buffer = buffer
                if let data { buffer.append(data) }
                if let request = HTTPRequest.parse(buffer) {
                    await self.respond(to: request, on: connection)
                } else if complete || error != nil || buffer.count > 256 * 1024 {
                    connection.cancel()
                } else {
                    self.receive(connection, buffer: buffer)
                }
            }
        }
    }

    private func respond(to request: HTTPRequest, on connection: NWConnection) async {
        let (status, type, body) = await route(request)
        var head = "HTTP/1.1 \(status)\r\nContent-Type: \(type)\r\nContent-Length: \(body.count)\r\n"
        head += "Cache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nConnection: close\r\n\r\n"
        var payload = Data(head.utf8)
        payload.append(body)
        connection.send(content: payload, completion: .contentProcessed { _ in connection.cancel() })
    }

    private func json(_ object: [String: Any]) -> Data {
        (try? JSONSerialization.data(withJSONObject: object)) ?? Data("{}".utf8)
    }

    private func route(_ request: HTTPRequest) async -> (String, String, Data) {
        guard request.query["token"] == token else {
            return ("403 Forbidden", "text/plain; charset=utf-8", Data("This link has expired. Scan the code on the TV again.".utf8))
        }
        // The page edits the profile that was active when the code was shown.
        guard currentProfile() == profileIndex else {
            return ("409 Conflict", "application/json", json(["error": "The TV switched profile. Scan the code again."]))
        }
        switch (request.method, request.path) {
        case ("GET", "/usenet"):
            return ("200 OK", "text/html; charset=utf-8", Data(UsenetPhonePage.html.utf8))
        case ("GET", "/usenet/sources"):
            return ("200 OK", "application/json", Data(usenet.phoneSnapshot().utf8))
        case ("POST", "/usenet/provider"):
            do {
                let name = try usenet.phoneProvider(body: request.bodyText)
                lastSaved = name
                return ("200 OK", "application/json", json(["saved": name]))
            } catch {
                return ("400 Bad Request", "application/json", json(["error": (error as NSError).localizedDescription]))
            }
        case ("POST", "/usenet/indexer"):
            do {
                let name = try usenet.phoneIndexer(body: request.bodyText)
                lastSaved = name
                return ("200 OK", "application/json", json(["saved": name]))
            } catch {
                return ("400 Bad Request", "application/json", json(["error": (error as NSError).localizedDescription]))
            }
        case ("POST", "/usenet/test/provider"):
            do {
                let provider = try usenet.phoneProviderForTest(body: request.bodyText)
                let message = await NntpProviderTester.test(provider, allowPrivate: usenet.settings.allowPrivateNetwork)
                let answer: [String: Any] = message.map { (m: String) -> [String: Any] in ["error": m] } ?? ["ok": true]
                return ("200 OK", "application/json", json(answer))
            } catch {
                return ("200 OK", "application/json", json(["error": (error as NSError).localizedDescription]))
            }
        case ("POST", "/usenet/formatter"):
            do {
                try usenet.phoneFormatter(body: request.bodyText)
                lastSaved = "Formatter"
                return ("200 OK", "application/json", json(["saved": "the formatter"]))
            } catch {
                return ("400 Bad Request", "application/json", json(["error": (error as NSError).localizedDescription]))
            }
        case ("GET", "/usenet/proxy"):
            return ("200 OK", "application/json", Data(usenet.phoneProxySnapshot().utf8))
        case ("POST", "/usenet/proxy"):
            do {
                try usenet.phoneSaveProxy(body: request.bodyText)
                lastSaved = "Indexer proxy"
                return ("200 OK", "application/json", json(["saved": "the indexer proxy"]))
            } catch {
                return ("400 Bad Request", "application/json", json(["error": (error as NSError).localizedDescription]))
            }
        case ("POST", "/usenet/test/proxy"):
            let result = try? await usenet.phoneTestProxy(body: request.bodyText)
            let answer: [String: Any] = result?.ok == true ? ["ok": true, "message": result?.message ?? ""]
                : ["error": result?.message ?? "The test failed."]
            return ("200 OK", "application/json", json(answer))
        case ("POST", "/usenet/test/indexer"):
            let message = try? await usenet.phoneTestIndexer(body: request.bodyText)
            let answer: [String: Any] = message.flatMap { $0 }.map { (m: String) -> [String: Any] in ["error": m] } ?? ["ok": true]
            return ("200 OK", "application/json", json(answer))
        default:
            return ("404 Not Found", "text/plain", Data("Not found".utf8))
        }
    }
}

private struct HTTPRequest {
    let method: String
    let path: String
    let query: [String: String]
    let body: Data

    var bodyText: String { String(decoding: body, as: UTF8.self) }

    /// A complete request (headers and Content-Length body), or nil while more is needed.
    static func parse(_ data: Data) -> HTTPRequest? {
        guard let end = data.firstRange(of: Data("\r\n\r\n".utf8)) else { return nil }
        let head = String(decoding: data[data.startIndex..<end.lowerBound], as: UTF8.self)
        let lines = head.components(separatedBy: "\r\n")
        let parts = (lines.first ?? "").split(separator: " ")
        guard parts.count >= 2 else { return HTTPRequest(method: "", path: "", query: [:], body: Data()) }
        var length = 0
        for line in lines.dropFirst() {
            let pair = line.split(separator: ":", maxSplits: 1)
            if pair.count == 2, pair[0].lowercased() == "content-length" {
                length = Int(pair[1].trimmingCharacters(in: .whitespaces)) ?? 0
            }
        }
        let bodyStart = end.upperBound
        guard data.count - (bodyStart - data.startIndex) >= length else { return nil }
        let body = data[bodyStart..<(bodyStart + length)]
        let target = String(parts[1])
        let components = URLComponents(string: target)
        var query: [String: String] = [:]
        components?.queryItems?.forEach { query[$0.name] = $0.value ?? "" }
        return HTTPRequest(method: String(parts[0]), path: components?.path ?? target, query: query, body: Data(body))
    }
}

/// The phone page: lists, edit forms and tests over the TV's small JSON API.
enum UsenetPhonePage {
    static let html = """
<!DOCTYPE html>
<html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1.0">
<meta name="referrer" content="no-referrer"><title>KuvioTV – Usenet sources</title>
<style>
*{margin:0;padding:0;box-sizing:border-box}
body{font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,sans-serif;background:#000;color:#fff;line-height:1.5}
.page{max-width:600px;margin:0 auto;padding:0 1.25rem 5rem}
h1{font-size:1.4rem;text-align:center;padding:2rem 0 .5rem}
.intro{color:rgba(255,255,255,.5);font-size:.875rem;text-align:center;margin-bottom:1.5rem}
.tabs{display:grid;grid-template-columns:1fr 1fr;gap:.5rem;margin-bottom:1.5rem}
.tab{border:1px solid rgba(255,255,255,.12);border-radius:999px;background:transparent;color:rgba(255,255,255,.6);font:inherit;font-weight:600;padding:.8rem}
.tab.active{background:#fff;color:#000}
.item{display:block;width:100%;text-align:left;background:rgba(255,255,255,.05);border:1px solid rgba(255,255,255,.08);border-radius:16px;padding:.9rem 1rem;margin-bottom:.6rem;color:#fff;font:inherit}
.item b{display:block}.item span{color:rgba(255,255,255,.45);font-size:.8rem;word-break:break-all}
form{display:none;margin-top:1rem}form.open{display:block}
label{display:block;font-size:.72rem;color:rgba(255,255,255,.45);letter-spacing:.08em;text-transform:uppercase;margin-bottom:.4rem}
input,select{width:100%;background:transparent;border:1px solid rgba(255,255,255,.18);border-radius:12px;padding:.75rem .85rem;color:#fff;font:inherit;font-size:1rem;margin-bottom:1rem}
select option{color:#000}.row{display:grid;grid-template-columns:1fr 1fr;gap:.75rem}
.check{display:flex;align-items:center;gap:.6rem;margin-bottom:1rem;text-transform:none;letter-spacing:0;font-size:.9rem;color:rgba(255,255,255,.8)}
.check input{width:auto;margin:0}
.actions{display:flex;gap:.6rem}.btn{flex:1;background:transparent;border:1px solid rgba(255,255,255,.3);border-radius:100px;padding:.8rem;color:#fff;font:inherit;font-weight:600}
.btn.primary{background:#fff;color:#000}.hint{color:rgba(255,255,255,.45);font-size:.8rem;margin:-.5rem 0 1rem}
#status{margin-top:1rem;font-size:.9rem;min-height:1.4rem}.ok{color:#5cd18b}.err{color:#ff6b6b}
</style></head><body><div class="page">
<h1>Usenet sources</h1>
<p class="intro">Changes are saved on the TV right away. Saved passwords and API keys stay on the TV: leave them blank to keep them.</p>
<div class="tabs"><button class="tab active" id="tp" onclick="tab('p')">Providers</button><button class="tab" id="ti" onclick="tab('i')">Indexers</button></div>
<div id="lp"></div><div id="li" style="display:none"></div>
<form id="fp"><input type="hidden" name="id">
<label>Name</label><input name="name" required>
<label>Server host</label><input name="host" autocapitalize="off" autocorrect="off" placeholder="news.example.com" required>
<div class="row"><div><label>Port</label><input name="port" type="number" value="563"></div><div><label>Connections</label><input name="connections" type="number" value="20"></div></div>
<label class="check"><input type="checkbox" name="tls" checked> Use TLS (SSL)</label>
<label>Username</label><input name="username" autocapitalize="off" autocorrect="off">
<label>Password</label><input name="password" type="password" placeholder="Leave blank to keep the saved one">
<label>Priority</label><select name="priority"><option value="1">1 (highest)</option><option>2</option><option>3</option><option>4</option><option value="5">5 (lowest)</option></select>
<label class="check"><input type="checkbox" name="enabled" checked> Enabled</label>
<div class="actions"><button type="button" class="btn" onclick="test('provider')">Test</button><button type="button" class="btn primary" onclick="save('provider')">Save</button></div>
</form>
<form id="fi"><input type="hidden" name="id">
<label>Name</label><input name="name" required>
<label>URL</label><input name="apiUrl" autocapitalize="off" autocorrect="off" placeholder="https://api.nzbgeek.info/" required>
<label>API path</label><input name="apiPath" autocapitalize="off" autocorrect="off" value="/api">
<p class="hint">Appended to the URL. Leave empty when the URL is the complete endpoint.</p>
<label>API key</label><input name="apiKey" type="password" autocapitalize="off" placeholder="Leave blank to keep the saved one">
<div class="row"><div><label>Priority</label><select name="priority"><option value="1">1 (highest)</option><option>2</option><option>3</option><option>4</option><option value="5">5 (lowest)</option></select></div>
<div><label>Fetch limit</label><select name="fetchResultsLimit"><option value="-1">Default</option><option value="100">100</option><option value="200">200</option><option value="500">500</option><option value="1000">1000</option><option value="0">Unlimited</option></select></div></div>
<label>Search mode</label><select name="searchMode"><option value="AUTO">Automatic: ID, then title when the ID finds nothing</option><option value="FORCED_QUERY">Forced query: always by title</option><option value="BOTH">Both: ID and title</option></select>
<label class="check"><input type="checkbox" name="rejectConflictingIds" checked> Reject conflicting IDs</label>
<label class="check"><input type="checkbox" name="strictTitleMatching"> Hide ambiguous title matches</label>
<label>Movie categories</label><input name="movieCategories" autocapitalize="off" autocorrect="off" spellcheck="false" placeholder="2000">
<label>TV categories</label><input name="tvCategories" autocapitalize="off" autocorrect="off" spellcheck="false" placeholder="5000">
<p class="hint">Newznab category numbers, separated by commas. Leave blank to search 2000 for movies and 5000 for TV. Add an indexer's own categories when it files some releases outside them.</p>
<label>Request timeout</label><select name="timeoutSeconds"><option value="-1">Default (25 s)</option><option value="5">5 s</option><option value="10">10 s</option><option value="15">15 s</option><option value="20">20 s</option><option value="30">30 s</option><option value="45">45 s</option><option value="60">60 s</option><option value="90">90 s</option></select>
<p class="hint">How long each request to this indexer may take before it counts as failed.</p>
<label>Search/API User-Agent</label><input name="searchUserAgent" autocapitalize="off" autocorrect="off" spellcheck="false" maxlength="256" placeholder="Use global setting">
<label>NZB download User-Agent</label><input name="downloadUserAgent" autocapitalize="off" autocorrect="off" spellcheck="false" maxlength="256" placeholder="Use global setting">
<p class="hint">Sent to this indexer instead of the global User-Agents. Leave blank unless this indexer asks for a different one.</p>
<label class="check"><input type="checkbox" name="enabled" checked> Enabled</label>
<div class="actions"><button type="button" class="btn" onclick="test('indexer')">Test</button><button type="button" class="btn primary" onclick="save('indexer')">Save</button></div>
</form>
<button class="item" style="margin-top:1.5rem" onclick="openFormatter()"><b>Formatter</b><span id="formatterState"></span></button>
<form id="ff">
<label>Usenet addon name</label><input name="customAddonName" placeholder="Blank: group results by their label">
<p class="hint">One name for every Usenet result, such as Nuvio Usenet.</p>
<label>Result label format</label><input name="addonNameFormat" autocapitalize="off" autocorrect="off" placeholder="{indexer.name}">
<p class="hint">Variables: {indexer.name} {indexer.customName} {indexer.aggregator} {indexer.host} {indexer.url} {indexer.tagline}</p>
<div class="actions"><button type="button" class="btn primary" onclick="saveFormatter()">Save</button></div>
</form>
<button class="item" id="proxyItem" style="margin-top:1.5rem" onclick="openProxy()"><b>Indexer proxy</b><span id="proxyState"></span></button>
<form id="fx">
<p class="hint" style="margin-top:0">Indexer searches and NZB downloads go through this proxy, so indexers always see its address. Usenet providers are still reached directly. If the proxy can't be reached, indexer requests fail rather than going direct.</p>
<label>Proxy address</label><input name="address" autocapitalize="off" autocorrect="off" spellcheck="false" placeholder="socks5://host:1080 or http://host:3128">
<label>Username (optional)</label><input name="username" autocapitalize="off" autocorrect="off" spellcheck="false">
<label>Password (optional)</label><input name="password" type="password" autocomplete="new-password">
<div class="actions"><button type="button" class="btn" id="testProxy" onclick="testProxy()">Test</button><button type="button" class="btn primary" onclick="saveProxy(false)">Save</button></div>
<div class="actions" style="margin-top:.6rem"><button type="button" class="btn" id="proxyOff" onclick="saveProxy(true)">Turn off</button></div>
</form>
<div id="status"></div></div>
<script>
const token=new URLSearchParams(location.search).get('token');let data={providers:[],indexers:[]},cur='p';
function q(p){return p+'?token='+encodeURIComponent(token)}
function esc(s){return String(s==null?'':s).replace(/[&<>"]/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;'}[c]))}
function status(t,ok){const s=document.getElementById('status');s.textContent=t;s.className=ok?'ok':'err'}
function tab(t){cur=t;['p','i'].forEach(x=>{document.getElementById('t'+x).classList.toggle('active',x==t);document.getElementById('l'+x).style.display=x==t?'':'none';document.getElementById('f'+x).classList.remove('open')});status('',true)}
async function load(){const r=await fetch(q('/usenet/sources'));if(!r.ok){status((await r.json().catch(()=>({}))).error||'This link has expired.',false);return}data=await r.json();render()}
function render(){document.getElementById('formatterState').textContent=(data.customAddonName||'By result label')+' · '+(data.addonNameFormat||'{indexer.name}');
document.getElementById('lp').innerHTML=data.providers.map((p,i)=>'<button class="item" onclick="edit(\\'p\\','+i+')"><b>'+esc(p.name)+(p.enabled?'':' (off)')+'</b><span>'+esc(p.host)+':'+p.port+(p.tls?' · TLS':'')+' · '+p.connections+' connections · priority '+p.priority+'</span></button>').join('')+'<button class="item" onclick="edit(\\'p\\',-1)"><b>+ Add provider</b></button>';
document.getElementById('li').innerHTML=data.indexers.map((x,i)=>'<button class="item" onclick="edit(\\'i\\','+i+')"><b>'+esc(x.name)+(x.enabled?'':' (off)')+'</b><span>'+esc(x.apiUrl)+esc(x.apiPath)+' · priority '+x.priority+'</span></button>').join('')+'<button class="item" onclick="edit(\\'i\\',-1)"><b>+ Add indexer</b></button>'}
function edit(t,i){const f=document.getElementById('f'+t);f.reset();const o=i<0?null:(t=='p'?data.providers:data.indexers)[i];f.id.value=o?o.id:'';
if(o){for(const k in o){const e=f.elements[k];if(!e)continue;if(e.type=='checkbox')e.checked=!!o[k];else e.value=o[k]}}
if(t=='i'&&o)f.fetchResultsLimit.value=o.fetchResultsLimit==null?'-1':String(o.fetchResultsLimit);
if(t=='p')f.password.placeholder=o&&o.hasPassword?'Saved – leave blank to keep':'';if(t=='i')f.apiKey.placeholder=o&&o.hasKey?'Saved – leave blank to keep':'';
f.classList.add('open');f.scrollIntoView({behavior:'smooth'});status('',true)}
function body(kind){const f=document.getElementById(kind=='provider'?'fp':'fi');const o={};for(const e of f.elements){if(!e.name)continue;o[e.name]=e.type=='checkbox'?e.checked:e.value}
if(kind=='provider'){o.port=parseInt(o.port)||563;o.connections=parseInt(o.connections)||20}o.priority=parseInt(o.priority)||1;if(!o.id)delete o.id;
if(kind=='indexer'){const l=parseInt(o.fetchResultsLimit);if(l<0)o.fetchResultsLimit=null;else o.fetchResultsLimit=l;o.timeoutSeconds=parseInt(o.timeoutSeconds)||-1}return JSON.stringify(o)}
async function save(kind){status('Saving…',true);const r=await fetch(q('/usenet/'+kind),{method:'POST',body:body(kind)});const j=await r.json().catch(()=>({}));
if(r.ok){status('Saved '+j.saved+' on the TV.',true);await load()}else status(j.error||'Could not save.',false)}
async function test(kind){status('Testing…',true);const r=await fetch(q('/usenet/test/'+kind),{method:'POST',body:body(kind)});const j=await r.json().catch(()=>({}));
if(j.ok)status(kind=='provider'?'Signed in.':'The indexer works.',true);else status(j.error||'The test failed.',false)}
function openFormatter(){const f=document.getElementById('ff');f.customAddonName.value=data.customAddonName||'';f.addonNameFormat.value=data.addonNameFormat||'';f.classList.add('open');f.scrollIntoView({behavior:'smooth'});status('',true)}
async function saveFormatter(){const f=document.getElementById('ff');status('Saving…',true);const r=await fetch(q('/usenet/formatter'),{method:'POST',body:JSON.stringify({customAddonName:f.customAddonName.value,addonNameFormat:f.addonNameFormat.value})});const j=await r.json().catch(()=>({}));
if(r.ok){f.classList.remove('open');status('Saved the formatter on the TV.',true);await load()}else status(j.error||'Could not save.',false)}
let proxy=null;
async function loadProxy(){const r=await fetch(q('/usenet/proxy')).catch(()=>null);proxy=r&&r.ok?await r.json():null;
document.getElementById('proxyItem').style.display=proxy?'':'none';
if(proxy)document.getElementById('proxyState').textContent=proxy.unreadable?"Couldn't be read: set it again":(proxy.address||'Off: indexers see the TV\'s address')}
function openProxy(){const f=document.getElementById('fx');f.reset();f.address.value=proxy.address||'';f.username.value=proxy.username||'';
f.password.placeholder=proxy.hasPassword?'Saved – leave blank to keep':'';document.getElementById('proxyOff').style.display=(proxy.address||proxy.unreadable)?'':'none';
document.getElementById('testProxy').disabled=!proxy.testHost;f.classList.add('open');f.scrollIntoView({behavior:'smooth'});
status(proxy.testHost?'':'Add an indexer to test the proxy.',true)}
function proxyBody(off){const f=document.getElementById('fx');return JSON.stringify(off?{off:true}:{address:f.address.value,username:f.username.value,password:f.password.value})}
async function saveProxy(off){status('Saving…',true);const r=await fetch(q('/usenet/proxy'),{method:'POST',body:proxyBody(off)});const j=await r.json().catch(()=>({}));
if(r.ok){document.getElementById('fx').classList.remove('open');status(off?'Proxy turned off on the TV.':'Saved the proxy on the TV.',true);await loadProxy()}else status(j.error||'Could not save.',false)}
async function testProxy(){status('Connecting through the proxy…',true);const r=await fetch(q('/usenet/test/proxy'),{method:'POST',body:proxyBody(false)});const j=await r.json().catch(()=>({}));
if(j.ok)status(j.message,true);else status(j.error||'The test failed.',false)}
load();loadProxy();
</script></body></html>
"""
}

/// The QR screen for "Set up from phone".
struct UsenetPhoneSetupSheet: View {
    @EnvironmentObject private var app: AppModel
    @Environment(\.dismiss) private var dismiss
    @StateObject private var server: UsenetPhoneServer
    let onSaved: () -> Void

    init(usenet: UsenetManager, profileIndex: Int32, currentProfile: @escaping () -> Int32, onSaved: @escaping () -> Void) {
        _server = StateObject(wrappedValue: UsenetPhoneServer(usenet: usenet, profileIndex: profileIndex, currentProfile: currentProfile))
        self.onSaved = onSaved
    }

    var body: some View {
        HStack(spacing: 80) {
            if let url = server.url {
                QRCodeView(text: url, size: 380)
            } else {
                GlassSpinner().frame(width: 412, height: 412)
            }
            VStack(alignment: .leading, spacing: 24) {
                Text("Set up from phone").font(.title2).bold()
                Text("Scan the code with a phone on the same network to add, edit and test providers and indexers with its keyboard. Each save is applied here right away.")
                    .foregroundStyle(.secondary)
                if let url = server.url {
                    Text(url).font(.caption).foregroundStyle(.secondary)
                }
                if let failure = server.failure {
                    Text(failure).foregroundStyle(.red)
                }
                if let saved = server.lastSaved {
                    Label("Saved \(saved)", systemImage: "checkmark.circle.fill").foregroundStyle(.green)
                }
                Text("Uses plain HTTP on your local network: use it on a trusted network.")
                    .font(.caption).foregroundStyle(.secondary)
                Button("Done") { dismiss() }
            }
            .frame(maxWidth: 900, alignment: .leading)
        }
        .padding(80)
        .glassPanel(cornerRadius: 48)
        .onAppear { server.start() }
        .onDisappear {
            server.stop()
            onSaved()
        }
        .onChange(of: server.lastSaved) { _, _ in onSaved() }
    }
}
