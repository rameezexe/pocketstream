package com.pocketstream.app

import android.content.Context
import fi.iki.elonen.NanoHTTPD
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FilterInputStream
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger

/**
 * Embedded HTTP server — a faithful port of the Node prototype (../server.js).
 *
 * Routes:
 *   /                 web UI (assets/index.html)
 *   /login (POST)     PIN/token form submit -> sets cookie
 *   /api/meta         { root, ffmpeg, ffprobe }
 *   /api/list?p=      directory listing (JSON)
 *   /api/info?p=      duration / transcode flag (ffprobe)
 *   /raw?p=           file with HTTP Range (native video seek + images)
 *   /download?p=      file as attachment
 *   /stream?p=&start= mkv/avi via ffmpeg -> fragmented mp4 (copy when browser-friendly)
 *
 * Security model mirrors the Node version:
 *   - Access token required on every request (?t= or ps_tok cookie); constant-time compare.
 *   - DNS-rebinding defense: Host must be an IP literal / localhost.
 *   - Per-IP brute-force lockout on bad tokens.
 *   - Read-only; path-traversal jailed to [root]; dotfiles hidden; hardening headers.
 *   - Max concurrent ffmpeg transcodes (protects the phone).
 *
 * @param ffmpegBin  absolute path to an executable ffmpeg, or null (mkv -> download-only)
 * @param ffprobeBin absolute path to an executable ffprobe, or null
 */
class StreamServer(
    private val ctx: Context,
    @Volatile var root: File,
    port: Int,
    private val token: String,
    private val ffmpegBin: String?,
    private val ffprobeBin: String?
) : NanoHTTPD(port) {

    init {
        // /sdcard and friends are symlinks; canonicalize once so relativeTo()/safe()
        // (which canonicalize entries) agree and breadcrumbs/rel paths stay clean.
        root = try { root.canonicalFile } catch (e: Exception) { root }
    }

    val hasFfmpeg: Boolean get() = ffmpegBin != null

    private val nativeVideo = setOf("mp4", "m4v", "webm", "ogv", "mov")
    private val xcodeVideo = setOf("mkv", "avi", "flv", "ts", "m2ts", "wmv", "mpg", "mpeg", "vob", "3gp", "divx")
    private val image = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "svg", "avif")
    private val vok = setOf("h264", "avc1")
    private val aok = setOf("aac", "mp3")

    private val maxXcode = 2
    private val activeXcode = AtomicInteger(0)

    // --- request entry ------------------------------------------------------
    override fun serve(session: IHTTPSession): Response {
        val ip = session.remoteIpAddress ?: "?"

        if (!hostOK(session.headers["host"])) return sec(text(st(421, "Misdirected Request"), "bad host"))
        if (throttled(ip)) return sec(text(st(429, "Too Many Requests"), "too many attempts, wait a minute"))

        val cookieTok = cookieToken(session.headers["cookie"])
        val urlTok = session.parameters["t"]?.firstOrNull()
        val authed = tokenOK(cookieTok) || tokenOK(urlTok)

        if (!authed) {
            if (session.uri == "/login" && session.method == Method.POST) return handleLogin(session, ip)
            if (urlTok != null) noteFail(ip)
            return sendLogin(session.parameters.containsKey("bad"))
        }

        // first hit carrying a valid ?t= -> drop a cookie so media/api requests auto-auth
        val setCookie = tokenOK(urlTok) && !tokenOK(cookieTok)
        val p = session.parameters["p"]?.firstOrNull() ?: ""

        return try {
            when (session.uri) {
                "/", "/index.html" -> sec(asset("index.html", "text/html; charset=utf-8"), setCookie)
                "/api/meta" -> sec(json(JSONObject().put("root", root.absolutePath).put("ffmpeg", hasFfmpeg).put("ffprobe", hasFfmpeg)), setCookie)
                "/api/list" -> sec(list(p), setCookie)
                "/api/info" -> sec(info(p), setCookie)
                "/raw" -> sec(raw(session, p, false), setCookie)
                "/download" -> sec(raw(session, p, true), setCookie)
                "/stream" -> sec(stream(p, session.parameters["start"]?.firstOrNull()?.toDoubleOrNull() ?: 0.0), setCookie)
                else -> sec(text(Response.Status.NOT_FOUND, "not found"))
            }
        } catch (e: Exception) {
            sec(text(Response.Status.INTERNAL_ERROR, "error"))
        }
    }

    // --- auth ----------------------------------------------------------------
    private fun handleLogin(session: IHTTPSession, ip: String): Response {
        try { session.parseBody(HashMap()) } catch (_: Exception) {}
        val pin = session.parameters["pin"]?.firstOrNull() ?: ""
        return if (tokenOK(pin)) {
            sec(text(Response.Status.REDIRECT, "")).apply {
                addHeader("Set-Cookie", cookieStr()); addHeader("Location", "/")
            }
        } else {
            noteFail(ip)
            sec(text(Response.Status.REDIRECT, "")).apply { addHeader("Location", "/?bad=1") }
        }
    }

    private fun tokenOK(v: String?): Boolean {
        if (v.isNullOrEmpty()) return false
        return MessageDigest.isEqual(v.toByteArray(), token.toByteArray())
    }

    private fun cookieToken(cookie: String?): String? =
        cookie?.let { Regex("ps_tok=([^;]+)").find(it)?.groupValues?.get(1) }

    private fun cookieStr() = "ps_tok=$token; Path=/; Max-Age=86400; HttpOnly; SameSite=Strict"

    // DNS-rebinding defense: only serve when Host is an IP literal or localhost.
    private fun hostOK(host: String?): Boolean {
        val h = (host ?: "").substringBefore(":").lowercase()
        return h == "localhost" || h == "[::1]" ||
            Regex("^\\d{1,3}(\\.\\d{1,3}){3}$").matches(h) ||
            Regex("^\\[[0-9a-f:]+]$").matches(h)
    }

    // --- brute-force throttle (per IP) --------------------------------------
    private data class Fail(var n: Int, var until: Long)
    private val fails = HashMap<String, Fail>()
    private fun throttled(ip: String): Boolean = synchronized(fails) {
        fails[ip]?.let { it.until > System.currentTimeMillis() } ?: false
    }
    private fun noteFail(ip: String) = synchronized(fails) {
        val f = fails.getOrPut(ip) { Fail(0, 0) }
        f.n++
        if (f.n >= 10) { f.until = System.currentTimeMillis() + 60_000; f.n = 0 }
    }

    // --- listings ------------------------------------------------------------
    private fun list(rel: String): Response {
        val dir = safe(rel) ?: return forbidden()
        if (!dir.isDirectory) return text(Response.Status.NOT_FOUND, "not a dir")
        val arr = JSONArray()
        dir.listFiles()?.filterNot { it.name.startsWith(".") }
            ?.sortedWith(compareByDescending<File> { it.isDirectory }.thenBy { it.name.lowercase() })
            ?.forEach {
                arr.put(
                    JSONObject()
                        .put("name", it.name)
                        .put("rel", it.relativeTo(root).path.replace(File.separatorChar, '/'))
                        .put("dir", it.isDirectory)
                        .put("size", it.length())
                        .put("kind", if (it.isDirectory) "dir" else kind(it.extension))
                )
            }
        val out = JSONObject()
            .put("path", dir.relativeTo(root).path.replace(File.separatorChar, '/'))
            .put("parent", if (dir == root) JSONObject.NULL else dir.parentFile!!.relativeTo(root).path.replace(File.separatorChar, '/'))
            .put("entries", arr)
        return json(out)
    }

    private fun info(rel: String): Response {
        val f = safe(rel) ?: return forbidden()
        val k = kind(f.extension)
        val o = JSONObject().put("kind", k).put("duration", 0).put("transcode", false)
            .put("ffmpeg", hasFfmpeg).put("streamable", k == "native" || k == "image")
        if (k == "xcode") {
            val pr = probe(f)
            val vcopy = pr.vcodec in vok
            o.put("duration", pr.duration)
            // This LGPL build remuxes H.264 (and re-encodes audio to AAC) but can't
            // transcode other video codecs, so only H.264 video streams inline.
            o.put("streamable", hasFfmpeg && vcopy)
            o.put("transcode", !(vcopy && pr.acodec in aok))
            o.put("vcodec", pr.vcodec ?: JSONObject.NULL)
            o.put("acodec", pr.acodec ?: JSONObject.NULL)
        }
        return json(o)
    }

    /** File with HTTP Range support — this is what lets the PC browser seek. */
    private fun raw(session: IHTTPSession, rel: String, download: Boolean): Response {
        val f = safe(rel) ?: return forbidden()
        if (!f.isFile) return text(Response.Status.NOT_FOUND, "not found")
        val len = f.length()
        val mime = if (download) "application/octet-stream" else mimeOf(f.extension)
        val range = session.headers["range"]
        val r: Response
        if (range != null && range.startsWith("bytes=")) {
            val m = Regex("bytes=(\\d*)-(\\d*)").find(range)
            val start = m?.groupValues?.get(1)?.toLongOrNull() ?: 0L
            val end = (m?.groupValues?.get(2)?.toLongOrNull() ?: (len - 1)).coerceAtMost(len - 1)
            if (start >= len) {
                return text(st(416, "Range Not Satisfiable"), "").apply { addHeader("Content-Range", "bytes */$len") }
            }
            val fis = FileInputStream(f).apply { skip(start) }
            r = newFixedLengthResponse(Response.Status.PARTIAL_CONTENT, mime, fis, end - start + 1)
            r.addHeader("Content-Range", "bytes $start-$end/$len")
        } else {
            r = newFixedLengthResponse(Response.Status.OK, mime, FileInputStream(f), len)
        }
        r.addHeader("Accept-Ranges", "bytes")
        r.addHeader("Cache-Control", "private, no-store")
        if (download) r.addHeader("Content-Disposition", "attachment; filename=\"${f.name.replace("\"", "")}\"")
        return r
    }

    // --- ffmpeg --------------------------------------------------------------
    private data class Probe(val vcodec: String?, val acodec: String?, val duration: Double)

    private fun probe(file: File): Probe {
        val fp = ffprobeBin ?: return Probe(null, null, 0.0)
        fun run(vararg a: String): String = try {
            val pb = ProcessBuilder(listOf(fp) + a).redirectErrorStream(false)
            pb.redirectError(File("/dev/null"))
            val pr = pb.start()
            val out = pr.inputStream.bufferedReader().readText().trim()
            pr.waitFor()
            out
        } catch (e: Exception) { "" }
        val v = run("-v", "error", "-select_streams", "v:0", "-show_entries", "stream=codec_name", "-of", "default=nw=1:nk=1", file.absolutePath)
        val a = run("-v", "error", "-select_streams", "a:0", "-show_entries", "stream=codec_name", "-of", "default=nw=1:nk=1", file.absolutePath)
        val d = run("-v", "error", "-show_entries", "format=duration", "-of", "default=nw=1:nk=1", file.absolutePath).toDoubleOrNull() ?: 0.0
        return Probe(v.ifBlank { null }, a.ifBlank { null }, d)
    }

    /** mkv/avi -> fragmented mp4. Copies streams that are already browser-friendly. */
    private fun stream(rel: String, start: Double): Response {
        val file = safe(rel) ?: return forbidden()
        if (!file.isFile) return text(Response.Status.NOT_FOUND, "not found")
        val ff = ffmpegBin ?: return text(st(501, "Not Implemented"), "ffmpeg not installed")
        if (activeXcode.incrementAndGet() > maxXcode) {
            activeXcode.decrementAndGet()
            return text(st(503, "Service Unavailable"), "server busy — too many active streams").apply { addHeader("Retry-After", "5") }
        }
        try {
            val pr = probe(file)
            val vcopy = pr.vcodec in vok
            // No GPL encoder bundled: we can only remux H.264 video (copy). Anything else
            // falls back to download so the browser never receives an unplayable stream.
            if (!vcopy) {
                activeXcode.decrementAndGet()
                return text(st(415, "Unsupported Media Type"), "this video can't stream inline — download it instead")
            }
            val acopy = pr.acodec in aok
            val args = ArrayList<String>()
            args.add(ff)
            if (start > 0) { args.add("-ss"); args.add(start.toInt().toString()) }
            args.add("-i"); args.add(file.absolutePath)
            args.add("-c:v"); args.add("copy")
            args.add("-c:a"); args.add(if (acopy) "copy" else "aac")
            if (!acopy) args.addAll(listOf("-b:a", "128k"))
            args.addAll(listOf("-movflags", "frag_keyframe+empty_moov+default_base_moof", "-f", "mp4", "pipe:1"))

            val pb = ProcessBuilder(args).redirectErrorStream(false)
            pb.redirectError(File("/dev/null"))
            val proc = pb.start()
            val body = ProcInputStream(proc) { activeXcode.decrementAndGet() }
            val r = newChunkedResponse(Response.Status.OK, "video/mp4", body)
            r.addHeader("Cache-Control", "private, no-store")
            return r
        } catch (e: Exception) {
            activeXcode.decrementAndGet()
            return text(Response.Status.INTERNAL_ERROR, "ffmpeg failed")
        }
    }

    /** Stream wrapper that kills the ffmpeg process when the client disconnects. */
    private class ProcInputStream(
        private val proc: Process,
        private val onClose: () -> Unit
    ) : FilterInputStream(proc.inputStream) {
        @Volatile private var closed = false
        override fun close() {
            if (closed) return
            closed = true
            try { super.close() } catch (_: Exception) {}
            try { proc.destroy() } catch (_: Exception) {}
            try { onClose() } catch (_: Exception) {}
        }
    }

    // --- login page ----------------------------------------------------------
    private fun sendLogin(bad: Boolean): Response {
        val err = if (bad)
            "<p class=err>That code didn't match. Use the link from the phone.</p>" else ""
        val html = """<!doctype html><html><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover">
<meta name="theme-color" content="#0b0b12"><title>PocketStream</title>
<style>
 *{box-sizing:border-box}
 body{margin:0;min-height:100vh;display:grid;place-items:center;padding:24px;color:#f3f2f8;
   font-family:-apple-system,BlinkMacSystemFont,"Segoe UI",Roboto,sans-serif;
   background:radial-gradient(700px 420px at 50% -8%,rgba(124,108,246,.22),transparent 60%),linear-gradient(180deg,#15121f,#0b0b12 40%,#0b0b12)}
 .card{width:320px;max-width:100%;background:#17161f;border:1px solid #2a2838;border-radius:22px;
   padding:30px 26px;box-shadow:0 20px 50px rgba(0,0,0,.5)}
 .logo{width:54px;height:54px;border-radius:16px;display:grid;place-items:center;margin:0 auto 16px;
   background:linear-gradient(135deg,#7c6cf6,#b05cf2);box-shadow:0 10px 24px rgba(124,108,246,.5)}
 .logo svg{width:28px;height:28px}
 h1{font-size:20px;text-align:center;margin:0 0 4px}
 p.sub{text-align:center;color:#9b98ac;font-size:13px;margin:0 0 20px}
 .err{color:#f4717a;font-size:13px;text-align:center;margin:0 0 14px}
 input{width:100%;padding:14px;border-radius:13px;border:1px solid #2a2838;background:#0b0b12;color:#fff;
   font-size:15px;outline:none}
 input:focus{border-color:#7c6cf6}
 button{width:100%;margin-top:14px;padding:14px;border:0;border-radius:13px;color:#fff;font-size:15px;
   font-weight:700;cursor:pointer;background:linear-gradient(90deg,#7c6cf6,#b05cf2)}
</style></head>
<body><form class="card" method="POST" action="/login">
 <div class="logo"><svg viewBox="0 0 24 24" fill="none"><path d="M7 7a7 7 0 0 0 0 10M17 7a7 7 0 0 1 0 10" stroke="#fff" stroke-width="2" stroke-linecap="round"/><path d="M12 9.5l4 2.5-4 2.5z" fill="#fff"/></svg></div>
 <h1>PocketStream</h1><p class="sub">Enter the access code to continue</p>$err
 <input name="pin" type="password" placeholder="Access code" autofocus autocomplete="off">
 <button type="submit">Unlock</button>
</form></body></html>"""
        return sec(newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", html))
    }

    // --- helpers -------------------------------------------------------------
    private fun safe(rel: String): File? {
        val cleaned = rel.replace('\\', '/')
        val f = File(root, cleaned).canonicalFile
        val rootCanon = root.canonicalFile
        return if (f == rootCanon || f.path.startsWith(rootCanon.path + File.separator)) f else null
    }

    private fun kind(ext: String) = when (ext.lowercase()) {
        in nativeVideo -> "native"; in xcodeVideo -> "xcode"; in image -> "image"; else -> "file"
    }

    private fun asset(name: String, mime: String): Response {
        val bytes = ctx.assets.open(name).readBytes()
        return newFixedLengthResponse(Response.Status.OK, mime, bytes.inputStream(), bytes.size.toLong())
    }

    private fun json(o: JSONObject) = newFixedLengthResponse(Response.Status.OK, "application/json", o.toString())

    private fun text(status: Response.IStatus, body: String) =
        newFixedLengthResponse(status, "text/plain; charset=utf-8", body)

    private fun forbidden() = text(Response.Status.FORBIDDEN, "forbidden")

    /** Apply hardening headers (and optional auth cookie) to every response. */
    private fun sec(r: Response, setCookie: Boolean = false): Response {
        r.addHeader("X-Content-Type-Options", "nosniff")
        r.addHeader("X-Frame-Options", "DENY")
        r.addHeader("Referrer-Policy", "no-referrer")
        r.addHeader("Cross-Origin-Resource-Policy", "same-origin")
        if (setCookie) r.addHeader("Set-Cookie", cookieStr())
        return r
    }

    /** Ad-hoc status codes NanoHTTPD's enum doesn't ship. */
    private fun st(code: Int, descr: String) = object : Response.IStatus {
        override fun getRequestStatus() = code
        override fun getDescription() = "$code $descr"
    }

    private fun mimeOf(ext: String) = when (ext.lowercase()) {
        "mp4", "m4v" -> "video/mp4"; "webm" -> "video/webm"; "ogv" -> "video/ogg"; "mov" -> "video/quicktime"
        "jpg", "jpeg" -> "image/jpeg"; "png" -> "image/png"; "gif" -> "image/gif"; "webp" -> "image/webp"
        "bmp" -> "image/bmp"; "svg" -> "image/svg+xml"; "avif" -> "image/avif"
        "pdf" -> "application/pdf"; "txt" -> "text/plain; charset=utf-8"; else -> "application/octet-stream"
    }
}
