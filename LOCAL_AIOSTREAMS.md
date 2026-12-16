# AIOStreams on this device

**Settings → Integrations → AIOStreams (On device)** runs a complete AIOStreams
server on the device, with AIOStreams' own engine for usenet and torrent
streaming. It is separate from the built-in Usenet sources (`BUILT_IN_USENET.md`),
which keep working as before. Only Full builds include it, on Android 8 or later,
for `arm64-v8a`, `armeabi-v7a` and `x86_64`.

Turning it on unpacks the server, starts it and creates a configuration of its
own. Its streams then appear as the built-in **AIOStreams (On device)** addon.
That addon is never synced, since its address only works on this device.
Configure it on the TV or like any AIOStreams instance:

- **Configure on TV** edits the configuration with the remote, as the AIOMetadata
  settings do: services and their credentials, addons (add, remove, reorder, turn
  on or off and set every option), filters (resolutions, qualities, languages,
  subtitles, visual and audio tags, channels, encodes, stream types, keywords,
  release groups, size, cached and uncached, matching, duplicates), sorting and
  the result style. Addon and service options are drawn from the server's own
  `/api/v1/status`, so every addon it offers can be set up. Edits are a draft
  until **Save changes**, which sends the configuration back with
  `PUT /api/v1/user` and reloads the addon. It also covers addon fetching
  (all at once, groups with their conditions, or an exit condition), catalogs
  (fetched from the addons with `POST /api/v1/catalogs`, then renamed,
  reordered, shuffled, reversed, hidden, plus merged catalogs), stream
  expressions and regex (excluded, required, included, preferred and ranked,
  and synced lists), result limits, the custom formatter's templates, the
  proxy (with a shortcut that signs the built-in proxy in as this device), and
  NNTP server lists and indexer endpoints inside addon and service options.
  Fields it does not know are kept as they are. Its **Configure from
  phone** row shows the same QR code as below, and the screen reads the
  configuration again when the code is closed; it asks to save or discard
  unsaved TV edits first, so the two never overwrite each other.
- **Configure from phone** shows a QR code for the configure page. Sign in with
  the password shown, then add services, addons, usenet indexers and providers.
  Close the code after saving; the addon is then read again. While the code is
  shown, the server is open to the local network.
- **Dashboard from phone** opens the server dashboard: settings, logs, streams
  and library. Sign in as `admin` with the same password. The same login works
  for the SABnzbd and qBittorrent APIs, WebDAV shares and the proxy.
- **Allow other devices** keeps the server reachable on the local network, as a
  hosted AIOStreams is. Use it for Stremio or Jellyfin clients elsewhere, the
  download-client APIs and shares. Addresses the server hands out then use the
  device's network address. Use it only on a trusted network.
- **New configuration** starts over with an empty configuration and a new
  password.

While it is on, a foreground service keeps it running in the background, so
torrents seed and library downloads continue. Data lives in the app's files,
and caches in the app's cache. The server's recent log is listed on the
settings page.

Everything a hosted AIOStreams does works except the FUSE library mount, which
Android does not allow apps to use. WebDAV and NFS shares serve the same library.

## Runtime

`native/aiostreams/manifest.json` pins a release of the **Embedded Android
runtime** workflow in chrisk325/AIOStreams (`packages/embedded`). That release
has the server bundle plus, for each processor, Node, the engine and impersonate.
The build downloads each file once into `native/aiostreams/prebuilt/` and rejects
any file whose SHA-256 differs. To update, run the workflow with a new tag and
copy its `manifest.json` here. With no release pinned (`"tag": null`), builds
leave the runtime out and the integration stays hidden. `-PaiostreamsEmbedded=false`
also leaves it out.
