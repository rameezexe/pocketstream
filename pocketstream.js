#!/usr/bin/env node
/*
 * PocketStream â€” stream your phone's files to a locked-down PC over the LAN/hotspot.
 * Zero install on the PC: it just opens a link in the browser.
 *
 * Security model (LAN HTTP server hardening):
 *   - Access token required for every request (auto-generated, or set PIN=).
 *     The startup banner prints the full URL with the token baked in.
 *   - DNS-rebinding defense: Host header must be an IP literal / localhost.
 *   - Brute-force throttle on bad tokens (per-IP lockout).
 *   - Read-only. No upload/delete/rename routes exist. Path-traversal proof.
 *   - Resource caps: max concurrent ffmpeg transcodes (protects the phone).
 *   - Hardening headers; dotfiles hidden; explicit share dir.
 *
 * Run:  node server.js [shareDir]
 *   PORT=8080 PIN=1234 MAX_TRANSCODES=2 node server.js /sdcard/Download
 *
 * Deps: none (Node built-ins). ffmpeg/ffprobe required for mkv/avi only.
 */
'use strict';
const http = require('http');
const fs = require('fs');
const fsp = require('fs/promises');
const path = require('path');
const os = require('os');
const crypto = require('crypto');
const { spawn, spawnSync } = require('child_process');

const ROOT = path.resolve(process.argv[2] || process.env.SHARE_DIR || process.cwd());
const PORT = parseInt(process.env.PORT || '8080', 10);
// Secret access token. Human PIN if provided, else a strong random url-safe token.
const TOKEN = (process.env.PIN || '').trim() || crypto.randomBytes(12).toString('base64url');
const IS_PIN = !!(process.env.PIN || '').trim();
const MAX_XCODE = parseInt(process.env.MAX_TRANSCODES || '2', 10);
const PUBLIC = path.join(__dirname, 'public');
const INDEX_B64 = 'PCFkb2N0eXBlIGh0bWw+CjxodG1sIGxhbmc9ImVuIj4KPGhlYWQ+CjxtZXRhIGNoYXJzZXQ9InV0Zi04Ij4KPG1ldGEgbmFtZT0idmlld3BvcnQiIGNvbnRlbnQ9IndpZHRoPWRldmljZS13aWR0aCwgaW5pdGlhbC1zY2FsZT0xIj4KPHRpdGxlPlBvY2tldFN0cmVhbTwvdGl0bGU+CjxzdHlsZT4KICA6cm9vdCB7IC0tYmc6IzBiMGYxNDsgLS1wYW5lbDojMTYxYjIyOyAtLXBhbmVsMjojMWMyMzJjOyAtLWxpbmU6IzI4MzAzOTsgLS1mZzojZTZlZGYzOyAtLW11dDojOGI5NDllOyAtLWFjYzojMmY4MWY3OyAtLWdybjojMjM4NjM2OyB9CiAgKiB7IGJveC1zaXppbmc6Ym9yZGVyLWJveDsgfQogIGJvZHkgeyBtYXJnaW46MDsgZm9udC1mYW1pbHk6c3lzdGVtLXVpLFNlZ29lIFVJLFJvYm90byxzYW5zLXNlcmlmOyBiYWNrZ3JvdW5kOnZhcigtLWJnKTsgY29sb3I6dmFyKC0tZmcpOyB9CiAgaGVhZGVyIHsgcG9zaXRpb246c3RpY2t5OyB0b3A6MDsgYmFja2dyb3VuZDp2YXIoLS1wYW5lbCk7IGJvcmRlci1ib3R0b206MXB4IHNvbGlkIHZhcigtLWxpbmUpOyBwYWRkaW5nOjEycHggMTZweDsgZGlzcGxheTpmbGV4OyBhbGlnbi1pdGVtczpjZW50ZXI7IGdhcDoxMnB4OyB6LWluZGV4OjU7IH0KICBoZWFkZXIgaDEgeyBmb250LXNpemU6MTdweDsgbWFyZ2luOjA7IH0KICBoZWFkZXIgLmJhZGdlIHsgZm9udC1zaXplOjExcHg7IGNvbG9yOnZhcigtLW11dCk7IGJvcmRlcjoxcHggc29saWQgdmFyKC0tbGluZSk7IHBhZGRpbmc6MnB4IDhweDsgYm9yZGVyLXJhZGl1czoyMHB4OyB9CiAgLndyYXAgeyBtYXgtd2lkdGg6ODgwcHg7IG1hcmdpbjowIGF1dG87IHBhZGRpbmc6MTZweDsgfQogIC5jcnVtYiB7IGNvbG9yOnZhcigtLW11dCk7IGZvbnQtc2l6ZToxM3B4OyBtYXJnaW46NHB4IDAgMTRweDsgd29yZC1icmVhazpicmVhay1hbGw7IH0KICAuY3J1bWIgYSB7IGNvbG9yOnZhcigtLWFjYyk7IHRleHQtZGVjb3JhdGlvbjpub25lOyBjdXJzb3I6cG9pbnRlcjsgfQogIHVsLmxpc3QgeyBsaXN0LXN0eWxlOm5vbmU7IG1hcmdpbjowOyBwYWRkaW5nOjA7IH0KICBsaS5yb3cgeyBkaXNwbGF5OmZsZXg7IGFsaWduLWl0ZW1zOmNlbnRlcjsgZ2FwOjEycHg7IHBhZGRpbmc6MTFweCAxMnB4OyBib3JkZXI6MXB4IHNvbGlkIHZhcigtLWxpbmUpOyBib3JkZXItcmFkaXVzOjEwcHg7IG1hcmdpbi1ib3R0b206OHB4OyBiYWNrZ3JvdW5kOnZhcigtLXBhbmVsKTsgfQogIGxpLnJvdyAuaWNvIHsgZm9udC1zaXplOjIwcHg7IHdpZHRoOjI0cHg7IHRleHQtYWxpZ246Y2VudGVyOyB9CiAgbGkucm93IC5uYW1lIHsgZmxleDoxOyBtaW4td2lkdGg6MDsgb3ZlcmZsb3c6aGlkZGVuOyB0ZXh0LW92ZXJmbG93OmVsbGlwc2lzOyB3aGl0ZS1zcGFjZTpub3dyYXA7IGN1cnNvcjpwb2ludGVyOyB9CiAgbGkucm93IC5zaXplIHsgY29sb3I6dmFyKC0tbXV0KTsgZm9udC1zaXplOjEycHg7IHdoaXRlLXNwYWNlOm5vd3JhcDsgfQogIGxpLnJvdy5kaXIgLm5hbWUgeyBjb2xvcjp2YXIoLS1mZyk7IGZvbnQtd2VpZ2h0OjUwMDsgfQogIC5idG4geyBib3JkZXI6MDsgYm9yZGVyLXJhZGl1czo4cHg7IHBhZGRpbmc6N3B4IDEycHg7IGZvbnQtc2l6ZToxM3B4OyBjdXJzb3I6cG9pbnRlcjsgY29sb3I6I2ZmZjsgfQogIC5idG4ucGxheSB7IGJhY2tncm91bmQ6dmFyKC0tZ3JuKTsgfQogIC5idG4uZGwgeyBiYWNrZ3JvdW5kOnZhcigtLXBhbmVsMik7IGJvcmRlcjoxcHggc29saWQgdmFyKC0tbGluZSk7IGNvbG9yOnZhcigtLWZnKTsgfQogIC5lbXB0eSB7IGNvbG9yOnZhcigtLW11dCk7IHRleHQtYWxpZ246Y2VudGVyOyBwYWRkaW5nOjQwcHg7IH0KICAvKiBwbGF5ZXIgKi8KICAjcGxheWVyIHsgcG9zaXRpb246Zml4ZWQ7IGluc2V0OjA7IGJhY2tncm91bmQ6cmdiYSgwLDAsMCwuOTIpOyBkaXNwbGF5Om5vbmU7IGZsZXgtZGlyZWN0aW9uOmNvbHVtbjsgei1pbmRleDoyMDsgfQogICNwbGF5ZXIuc2hvdyB7IGRpc3BsYXk6ZmxleDsgfQogICNwbGF5ZXIgLnRvcCB7IHBhZGRpbmc6MTJweCAxNnB4OyBkaXNwbGF5OmZsZXg7IGFsaWduLWl0ZW1zOmNlbnRlcjsgZ2FwOjEycHg7IGJvcmRlci1ib3R0b206MXB4IHNvbGlkIHZhcigtLWxpbmUpOyB9CiAgI3BsYXllciAudG9wIC50IHsgZmxleDoxOyBmb250LXNpemU6MTRweDsgb3ZlcmZsb3c6aGlkZGVuOyB0ZXh0LW92ZXJmbG93OmVsbGlwc2lzOyB3aGl0ZS1zcGFjZTpub3dyYXA7IH0KICAjcGxheWVyIC54IHsgYmFja2dyb3VuZDpub25lOyBib3JkZXI6MDsgY29sb3I6I2ZmZjsgZm9udC1zaXplOjI2cHg7IGN1cnNvcjpwb2ludGVyOyBsaW5lLWhlaWdodDoxOyB9CiAgI3BsYXllciAuc3RhZ2UgeyBmbGV4OjE7IGRpc3BsYXk6Z3JpZDsgcGxhY2UtaXRlbXM6Y2VudGVyOyBwYWRkaW5nOjEwcHg7IG1pbi1oZWlnaHQ6MDsgfQogICNwbGF5ZXIgdmlkZW8sICNwbGF5ZXIgaW1nIHsgbWF4LXdpZHRoOjEwMCU7IG1heC1oZWlnaHQ6MTAwJTsgYm9yZGVyLXJhZGl1czo4cHg7IGJhY2tncm91bmQ6IzAwMDsgfQogICNwbGF5ZXIgLmN0bCB7IHBhZGRpbmc6MTBweCAxNnB4IDE4cHg7IGJvcmRlci10b3A6MXB4IHNvbGlkIHZhcigtLWxpbmUpOyB9CiAgI3NlZWtyb3cgeyBkaXNwbGF5OmZsZXg7IGFsaWduLWl0ZW1zOmNlbnRlcjsgZ2FwOjEwcHg7IH0KICAjc2Vla3JvdyBpbnB1dFt0eXBlPXJhbmdlXSB7IGZsZXg6MTsgfQogICNzZWVrcm93IC50dCB7IGZvbnQtc2l6ZToxMnB4OyBjb2xvcjp2YXIoLS1tdXQpOyBtaW4td2lkdGg6OTZweDsgdGV4dC1hbGlnbjpyaWdodDsgfQogIC5oaW50IHsgZm9udC1zaXplOjEycHg7IGNvbG9yOnZhcigtLW11dCk7IG1hcmdpbi10b3A6NnB4OyB9CiAgLndhcm4geyBiYWNrZ3JvdW5kOiMyYTFmMDA7IGJvcmRlcjoxcHggc29saWQgIzVjNDQwMDsgY29sb3I6I2YwYzY3NDsgcGFkZGluZzoxMHB4IDEycHg7IGJvcmRlci1yYWRpdXM6OHB4OyBmb250LXNpemU6MTNweDsgbWFyZ2luLWJvdHRvbToxNHB4OyBkaXNwbGF5Om5vbmU7IH0KPC9zdHlsZT4KPC9oZWFkPgo8Ym9keT4KPGhlYWRlcj4KICA8aDE+8J+ToSBQb2NrZXRTdHJlYW08L2gxPgogIDxzcGFuIGNsYXNzPSJiYWRnZSIgaWQ9ImZmYmFkZ2UiPuKApjwvc3Bhbj4KPC9oZWFkZXI+Cgo8ZGl2IGNsYXNzPSJ3cmFwIj4KICA8ZGl2IGNsYXNzPSJ3YXJuIiBpZD0iZmZ3YXJuIj7imqAgZmZtcGVnIGlzbid0IGluc3RhbGxlZCBvbiB0aGUgcGhvbmUg4oCUIDxiPi5ta3YvLmF2aSBjYW4gb25seSBiZSBkb3dubG9hZGVkPC9iPiwgbm90IHN0cmVhbWVkIGlubGluZS4gUnVuIDxjb2RlPnBrZyBpbnN0YWxsIGZmbXBlZzwvY29kZT4gaW4gVGVybXV4IGFuZCByZXN0YXJ0LjwvZGl2PgogIDxkaXYgY2xhc3M9ImNydW1iIiBpZD0iY3J1bWIiPjwvZGl2PgogIDx1bCBjbGFzcz0ibGlzdCIgaWQ9Imxpc3QiPjwvdWw+CiAgPGRpdiBjbGFzcz0iZW1wdHkiIGlkPSJlbXB0eSIgc3R5bGU9ImRpc3BsYXk6bm9uZSI+RW1wdHkgZm9sZGVyPC9kaXY+CjwvZGl2PgoKPGRpdiBpZD0icGxheWVyIj4KICA8ZGl2IGNsYXNzPSJ0b3AiPjxkaXYgY2xhc3M9InQiIGlkPSJwdGl0bGUiPjwvZGl2PjxidXR0b24gY2xhc3M9IngiIG9uY2xpY2s9ImNsb3NlUGxheWVyKCkiPsOXPC9idXR0b24+PC9kaXY+CiAgPGRpdiBjbGFzcz0ic3RhZ2UiIGlkPSJzdGFnZSI+PC9kaXY+CiAgPGRpdiBjbGFzcz0iY3RsIiBpZD0iY3RsIiBzdHlsZT0iZGlzcGxheTpub25lIj4KICAgIDxkaXYgaWQ9InNlZWtyb3ciPgogICAgICA8YnV0dG9uIGNsYXNzPSJidG4gZGwiIG9uY2xpY2s9InNlZWtCeSgtNjApIj7iiJIxbTwvYnV0dG9uPgogICAgICA8aW5wdXQgdHlwZT0icmFuZ2UiIGlkPSJzZWVrIiBtaW49IjAiIG1heD0iMTAwIiB2YWx1ZT0iMCI+CiAgICAgIDxidXR0b24gY2xhc3M9ImJ0biBkbCIgb25jbGljaz0ic2Vla0J5KDYwKSI+KzFtPC9idXR0b24+CiAgICAgIDxzcGFuIGNsYXNzPSJ0dCIgaWQ9InR0Ij4wOjAwIC8gMDowMDwvc3Bhbj4KICAgIDwvZGl2PgogICAgPGRpdiBjbGFzcz0iaGludCI+VHJhbnNjb2RlZCBzdHJlYW0g4oCUIGRyYWcgdG8ganVtcCAocmVzdGFydHMgZnJvbSB0aGF0IHBvaW50KS4gTmF0aXZlIE1QNC9XRUJNIHNlZWsgaW5zdGFudGx5IHdpdGggdGhlIG5vcm1hbCBiYXIuPC9kaXY+CiAgPC9kaXY+CjwvZGl2PgoKPHNjcmlwdD4KY29uc3QgJCA9IHMgPT4gZG9jdW1lbnQucXVlcnlTZWxlY3RvcihzKTsKbGV0IE1FVEEgPSB7IGZmbXBlZzpmYWxzZSB9OwpsZXQgY3VyID0gbnVsbDsgLy8gY3VycmVudCB4Y29kZSBwbGF5YmFjayBzdGF0ZSB7cmVsLCBkdXJhdGlvbiwgc3RhcnR9CgpmdW5jdGlvbiBmbXRTaXplKG4peyBpZihuPT1udWxsKSByZXR1cm4gJyc7IGNvbnN0IHU9WydCJywnS0InLCdNQicsJ0dCJ107IGxldCBpPTA7IHdoaWxlKG4+PTEwMjQmJmk8Myl7bi89MTAyNDtpKys7fSByZXR1cm4gbi50b0ZpeGVkKGk/MTowKSsnICcrdVtpXTsgfQpmdW5jdGlvbiBmbXRUaW1lKHMpeyBzPU1hdGgubWF4KDAsTWF0aC5mbG9vcihzfHwwKSk7IGNvbnN0IGg9TWF0aC5mbG9vcihzLzM2MDApLG09TWF0aC5mbG9vcihzJTM2MDAvNjApLHg9cyU2MDsgcmV0dXJuIChoP2grJzonOicnKStTdHJpbmcobSkucGFkU3RhcnQoaD8yOjEsJzAnKSsnOicrU3RyaW5nKHgpLnBhZFN0YXJ0KDIsJzAnKTsgfQpmdW5jdGlvbiBpY29uKGspeyByZXR1cm4ge2Rpcjon8J+TgScsbmF0aXZlOifwn46sJyx4Y29kZTon8J+OrCcsaW1hZ2U6J/CflrzvuI8nLGZpbGU6J/Cfk4QnfVtrXXx8J/Cfk4QnOyB9Cgphc3luYyBmdW5jdGlvbiBib290KCl7CiAgTUVUQSA9IGF3YWl0IChhd2FpdCBmZXRjaCgnL2FwaS9tZXRhJykpLmpzb24oKTsKICAkKCcjZmZiYWRnZScpLnRleHRDb250ZW50ID0gTUVUQS5mZm1wZWcgPyAnZmZtcGVnIOKckyBta3YgcmVhZHknIDogJ25vIGZmbXBlZyc7CiAgaWYoIU1FVEEuZmZtcGVnKSAkKCcjZmZ3YXJuJykuc3R5bGUuZGlzcGxheT0nYmxvY2snOwogIGxvYWQoJycpOwp9CmFzeW5jIGZ1bmN0aW9uIGxvYWQocmVsKXsKICBjb25zdCByID0gYXdhaXQgKGF3YWl0IGZldGNoKCcvYXBpL2xpc3Q/cD0nK2VuY29kZVVSSUNvbXBvbmVudChyZWwpKSkuanNvbigpOwogIGlmKHIuZXJyb3IpeyBhbGVydChyLmVycm9yKTsgcmV0dXJuOyB9CiAgcmVuZGVyQ3J1bWIoci5wYXRoLCByLnBhcmVudCk7CiAgY29uc3QgdWw9JCgnI2xpc3QnKTsgdWwuaW5uZXJIVE1MPScnOwogICQoJyNlbXB0eScpLnN0eWxlLmRpc3BsYXkgPSByLmVudHJpZXMubGVuZ3RoPyAnbm9uZSc6J2Jsb2NrJzsKICBmb3IoY29uc3QgZSBvZiByLmVudHJpZXMpewogICAgY29uc3QgbGk9ZG9jdW1lbnQuY3JlYXRlRWxlbWVudCgnbGknKTsgbGkuY2xhc3NOYW1lPSdyb3cnKyhlLmRpcj8nIGRpcic6JycpOwogICAgY29uc3QgcGxheWFibGUgPSBlLmtpbmQ9PT0nbmF0aXZlJyB8fCBlLmtpbmQ9PT0naW1hZ2UnIHx8IChlLmtpbmQ9PT0neGNvZGUnICYmIE1FVEEuZmZtcGVnKTsKICAgIGxpLmlubmVySFRNTCA9IGA8c3BhbiBjbGFzcz0iaWNvIj4ke2ljb24oZS5raW5kKX08L3NwYW4+CiAgICAgIDxzcGFuIGNsYXNzPSJuYW1lIj4ke2VzY2FwZUh0bWwoZS5uYW1lKX08L3NwYW4+CiAgICAgIDxzcGFuIGNsYXNzPSJzaXplIj4ke2UuZGlyPycnOmZtdFNpemUoZS5zaXplKX08L3NwYW4+YDsKICAgIGNvbnN0IG5hbWU9bGkucXVlcnlTZWxlY3RvcignLm5hbWUnKTsKICAgIGlmKGUuZGlyKXsgbmFtZS5vbmNsaWNrPSgpPT5sb2FkKGUucmVsKTsgfQogICAgZWxzZSB7CiAgICAgIGlmKHBsYXlhYmxlKXsgY29uc3QgYj1kb2N1bWVudC5jcmVhdGVFbGVtZW50KCdidXR0b24nKTsgYi5jbGFzc05hbWU9J2J0biBwbGF5JzsgYi50ZXh0Q29udGVudD1lLmtpbmQ9PT0naW1hZ2UnPydWaWV3JzonUGxheSc7IGIub25jbGljaz0oKT0+b3Blbl8oZSk7IGxpLmFwcGVuZENoaWxkKGIpOyBuYW1lLm9uY2xpY2s9KCk9Pm9wZW5fKGUpOyB9CiAgICAgIGNvbnN0IGQ9ZG9jdW1lbnQuY3JlYXRlRWxlbWVudCgnYnV0dG9uJyk7IGQuY2xhc3NOYW1lPSdidG4gZGwnOyBkLnRleHRDb250ZW50PSdTYXZlJzsgZC5vbmNsaWNrPSgpPT5sb2NhdGlvbi5ocmVmPScvZG93bmxvYWQ/cD0nK2VuY29kZVVSSUNvbXBvbmVudChlLnJlbCk7IGxpLmFwcGVuZENoaWxkKGQpOwogICAgfQogICAgdWwuYXBwZW5kQ2hpbGQobGkpOwogIH0KfQpmdW5jdGlvbiByZW5kZXJDcnVtYihwLCBwYXJlbnQpewogIGNvbnN0IGM9JCgnI2NydW1iJyk7IGMuaW5uZXJIVE1MPScnOwogIGNvbnN0IHJvb3Q9ZG9jdW1lbnQuY3JlYXRlRWxlbWVudCgnYScpOyByb290LnRleHRDb250ZW50PSfijIIgcm9vdCc7IHJvb3Qub25jbGljaz0oKT0+bG9hZCgnJyk7IGMuYXBwZW5kQ2hpbGQocm9vdCk7CiAgaWYocCl7IGNvbnN0IHBhcnRzPXAuc3BsaXQoJy8nKTsgbGV0IGFjYz0nJzsKICAgIHBhcnRzLmZvckVhY2goKHNlZyxpKT0+eyBhY2M9YWNjP2FjYysnLycrc2VnOnNlZzsgYy5hcHBlbmQoJyAvICcpOyBjb25zdCBhPWRvY3VtZW50LmNyZWF0ZUVsZW1lbnQoJ2EnKTsgYS50ZXh0Q29udGVudD1zZWc7IGNvbnN0IHQ9YWNjOyBhLm9uY2xpY2s9KCk9PmxvYWQodCk7IGMuYXBwZW5kQ2hpbGQoYSk7IH0pOwogIH0KfQoKYXN5bmMgZnVuY3Rpb24gb3Blbl8oZSl7CiAgY29uc3Qgc3RhZ2U9JCgnI3N0YWdlJyk7IHN0YWdlLmlubmVySFRNTD0nJzsgJCgnI2N0bCcpLnN0eWxlLmRpc3BsYXk9J25vbmUnOwogICQoJyNwdGl0bGUnKS50ZXh0Q29udGVudD1lLm5hbWU7ICQoJyNwbGF5ZXInKS5jbGFzc0xpc3QuYWRkKCdzaG93Jyk7CiAgaWYoZS5raW5kPT09J2ltYWdlJyl7IGNvbnN0IGltZz1uZXcgSW1hZ2UoKTsgaW1nLnNyYz0nL3Jhdz9wPScrZW5jb2RlVVJJQ29tcG9uZW50KGUucmVsKTsgc3RhZ2UuYXBwZW5kQ2hpbGQoaW1nKTsgY3VyPW51bGw7IHJldHVybjsgfQogIGlmKGUua2luZD09PSduYXRpdmUnKXsgY29uc3Qgdj1kb2N1bWVudC5jcmVhdGVFbGVtZW50KCd2aWRlbycpOyB2LmNvbnRyb2xzPXRydWU7IHYuYXV0b3BsYXk9dHJ1ZTsgdi5zcmM9Jy9yYXc/cD0nK2VuY29kZVVSSUNvbXBvbmVudChlLnJlbCk7IHN0YWdlLmFwcGVuZENoaWxkKHYpOyBjdXI9bnVsbDsgcmV0dXJuOyB9CiAgLy8geGNvZGU6IGdldCBkdXJhdGlvbiwgc2V0IHVwIGN1c3RvbSBzZWVrIG92ZXIgYSB0cmFuc2NvZGVkIHN0cmVhbQogIGNvbnN0IGluZm8gPSBhd2FpdCAoYXdhaXQgZmV0Y2goJy9hcGkvaW5mbz9wPScrZW5jb2RlVVJJQ29tcG9uZW50KGUucmVsKSkpLmpzb24oKTsKICBjdXIgPSB7IHJlbDplLnJlbCwgZHVyYXRpb246aW5mby5kdXJhdGlvbnx8MCwgc3RhcnQ6MCB9OwogIGNvbnN0IHY9ZG9jdW1lbnQuY3JlYXRlRWxlbWVudCgndmlkZW8nKTsgdi5pZD0neHYnOyB2LmNvbnRyb2xzPXRydWU7IHYuYXV0b3BsYXk9dHJ1ZTsgc3RhZ2UuYXBwZW5kQ2hpbGQodik7CiAgcGxheUZyb20oMCk7CiAgJCgnI2N0bCcpLnN0eWxlLmRpc3BsYXk9J2Jsb2NrJzsKICBjb25zdCBzZWVrPSQoJyNzZWVrJyk7IHNlZWsudmFsdWU9MDsKICBzZWVrLm9uaW5wdXQ9KCk9PnsgaWYoY3VyKSAkKCcjdHQnKS50ZXh0Q29udGVudD1mbXRUaW1lKGN1ci5kdXJhdGlvbipzZWVrLnZhbHVlLzEwMCkrJyAvICcrZm10VGltZShjdXIuZHVyYXRpb24pOyB9OwogIHNlZWsub25jaGFuZ2U9KCk9PnsgaWYoY3VyKSBwbGF5RnJvbShjdXIuZHVyYXRpb24qc2Vlay52YWx1ZS8xMDApOyB9OwogIHYub250aW1ldXBkYXRlPSgpPT57IGlmKCFjdXIpIHJldHVybjsgY29uc3QgdD1jdXIuc3RhcnQrKHYuY3VycmVudFRpbWV8fDApOyAkKCcjdHQnKS50ZXh0Q29udGVudD1mbXRUaW1lKHQpKycgLyAnK2ZtdFRpbWUoY3VyLmR1cmF0aW9uKTsgaWYoY3VyLmR1cmF0aW9uKSBzZWVrLnZhbHVlPU1hdGgubWluKDEwMCx0L2N1ci5kdXJhdGlvbioxMDApOyB9Owp9CmZ1bmN0aW9uIHBsYXlGcm9tKHNlYyl7CiAgaWYoIWN1cikgcmV0dXJuOyBjdXIuc3RhcnQ9TWF0aC5tYXgoMCxzZWMpOwogIGNvbnN0IHY9JCgnI3h2Jyk7IHYuc3JjPScvc3RyZWFtP3A9JytlbmNvZGVVUklDb21wb25lbnQoY3VyLnJlbCkrJyZzdGFydD0nK01hdGguZmxvb3IoY3VyLnN0YXJ0KTsgdi5wbGF5KCkuY2F0Y2goKCk9Pnt9KTsKfQpmdW5jdGlvbiBzZWVrQnkoZCl7IGlmKGN1cikgcGxheUZyb20oY3VyLnN0YXJ0ICsgKCgkKCcjeHYnKS5jdXJyZW50VGltZSl8fDApICsgZCk7IH0KZnVuY3Rpb24gY2xvc2VQbGF5ZXIoKXsgJCgnI3BsYXllcicpLmNsYXNzTGlzdC5yZW1vdmUoJ3Nob3cnKTsgJCgnI3N0YWdlJykuaW5uZXJIVE1MPScnOyBjdXI9bnVsbDsgfQpmdW5jdGlvbiBlc2NhcGVIdG1sKHMpeyByZXR1cm4gcy5yZXBsYWNlKC9bJjw+IiddL2csYz0+KHsnJic6JyZhbXA7JywnPCc6JyZsdDsnLCc+JzonJmd0OycsJyInOicmcXVvdDsnLCInIjonJiMzOTsnfVtjXSkpOyB9CmRvY3VtZW50LmFkZEV2ZW50TGlzdGVuZXIoJ2tleWRvd24nLGU9PnsgaWYoZS5rZXk9PT0nRXNjYXBlJykgY2xvc2VQbGF5ZXIoKTsgfSk7CmJvb3QoKTsKPC9zY3JpcHQ+CjwvYm9keT4KPC9odG1sPgo=';

const NATIVE_VIDEO = new Set(['.mp4', '.m4v', '.webm', '.ogv', '.mov']);
const XCODE_VIDEO  = new Set(['.mkv', '.avi', '.flv', '.ts', '.m2ts', '.wmv', '.mpg', '.mpeg', '.vob', '.3gp', '.divx']);
const IMAGE        = new Set(['.jpg', '.jpeg', '.png', '.gif', '.webp', '.bmp', '.svg', '.avif']);
const MIME = {
  '.mp4': 'video/mp4', '.m4v': 'video/mp4', '.mov': 'video/quicktime',
  '.webm': 'video/webm', '.ogv': 'video/ogg',
  '.jpg': 'image/jpeg', '.jpeg': 'image/jpeg', '.png': 'image/png', '.gif': 'image/gif',
  '.webp': 'image/webp', '.bmp': 'image/bmp', '.svg': 'image/svg+xml', '.avif': 'image/avif',
  '.pdf': 'application/pdf', '.txt': 'text/plain; charset=utf-8',
  '.html': 'text/html; charset=utf-8', '.js': 'text/javascript', '.css': 'text/css',
};

// Hardening headers applied to every response.
const SEC = {
  'X-Content-Type-Options': 'nosniff',
  'X-Frame-Options': 'DENY',
  'Referrer-Policy': 'no-referrer',
  'Cross-Origin-Resource-Policy': 'same-origin',
};

// --- ffmpeg detection -------------------------------------------------------
function has(bin) { try { return spawnSync(bin, ['-version']).status === 0; } catch { return false; } }
const HAS_FFMPEG = has('ffmpeg');
const HAS_FFPROBE = has('ffprobe');
let activeXcode = 0; // concurrent transcode guard

// --- helpers ----------------------------------------------------------------
function lanIPs() {
  const out = [];
  const ifs = os.networkInterfaces();
  for (const name of Object.keys(ifs)) for (const ni of ifs[name] || [])
    if (ni.family === 'IPv4' && !ni.internal) out.push(ni.address);
  out.sort((a, b) => rank(a) - rank(b));
  return out;
}
function rank(ip) {
  if (ip.startsWith('192.168.43.') || ip.startsWith('192.168.49.')) return 0;
  if (ip.startsWith('10.')) return 1;
  if (ip.startsWith('192.168.')) return 2;
  if (ip.startsWith('172.')) return 3;
  return 9;
}
function safe(rel) {
  const clean = decodeURIComponent(rel || '').replace(/\\/g, '/');
  const abs = path.resolve(ROOT, '.' + path.posix.normalize('/' + clean));
  if (abs !== ROOT && !abs.startsWith(ROOT + path.sep)) return null;
  return abs;
}
function relOf(abs) { return path.relative(ROOT, abs).split(path.sep).join('/'); }
function kind(ext) {
  if (NATIVE_VIDEO.has(ext)) return 'native';
  if (XCODE_VIDEO.has(ext)) return 'xcode';
  if (IMAGE.has(ext)) return 'image';
  return 'file';
}
function json(res, code, obj) {
  const body = Buffer.from(JSON.stringify(obj));
  res.writeHead(code, { ...SEC, 'Content-Type': 'application/json', 'Content-Length': body.length });
  res.end(body);
}
// constant-time token compare
function tokenOK(v) {
  if (!v) return false;
  const a = Buffer.from(String(v)); const b = Buffer.from(TOKEN);
  return a.length === b.length && crypto.timingSafeEqual(a, b);
}

// --- ffprobe ----------------------------------------------------------------
function probe(file) {
  if (!HAS_FFPROBE) return { vcodec: null, acodec: null, duration: 0 };
  const run = (a) => (spawnSync('ffprobe', a, { encoding: 'utf8' }).stdout || '').trim();
  const vcodec = run(['-v', 'error', '-select_streams', 'v:0', '-show_entries', 'stream=codec_name', '-of', 'default=nw=1:nk=1', file]);
  const acodec = run(['-v', 'error', '-select_streams', 'a:0', '-show_entries', 'stream=codec_name', '-of', 'default=nw=1:nk=1', file]);
  const dur = parseFloat(run(['-v', 'error', '-show_entries', 'format=duration', '-of', 'default=nw=1:nk=1', file])) || 0;
  return { vcodec, acodec, duration: dur };
}
const VOK = new Set(['h264', 'avc1']);
const AOK = new Set(['aac', 'mp3']);

// --- auth / abuse protection ------------------------------------------------
const fails = new Map(); // ip -> { n, until }
function throttled(ip) {
  const f = fails.get(ip);
  return f && f.until > Date.now();
}
function noteFail(ip) {
  const f = fails.get(ip) || { n: 0, until: 0 };
  f.n++;
  if (f.n >= 10) { f.until = Date.now() + 60_000; f.n = 0; } // 1-min lockout after 10 bad tries
  fails.set(ip, f);
}
function cookieToken(req) {
  const m = (req.headers.cookie || '').match(/ps_tok=([^;]+)/);
  return m ? m[1] : null;
}
function authed(req, u) {
  return tokenOK(cookieToken(req)) || tokenOK(u.searchParams.get('t'));
}
// DNS-rebinding defense: only serve when Host is an IP literal or localhost.
function hostOK(req) {
  const h = (req.headers.host || '').split(':')[0].toLowerCase();
  return h === 'localhost' || h === '[::1]' || /^\d{1,3}(\.\d{1,3}){3}$/.test(h) || /^\[[0-9a-f:]+\]$/.test(h);
}

// --- request handler --------------------------------------------------------
const server = http.createServer(async (req, res) => {
  const ip = req.socket.remoteAddress || '?';
  const u = new URL(req.url, 'http://x');
  const p = u.pathname;

  if (!hostOK(req)) { res.writeHead(421, SEC); return res.end('bad host'); }
  if (throttled(ip)) { res.writeHead(429, SEC); return res.end('too many attempts, wait a minute'); }

  if (!authed(req, u)) {
    if (p === '/login' && req.method === 'POST') {
      let b = ''; req.on('data', c => (b += c));
      req.on('end', () => {
        const tok = new URLSearchParams(b).get('pin') || '';
        if (tokenOK(tok)) { res.writeHead(302, { ...SEC, 'Set-Cookie': cookieStr(), Location: '/' }); res.end(); }
        else { noteFail(ip); res.writeHead(302, { ...SEC, Location: '/?bad=1' }); res.end(); }
      });
      return;
    }
    if (u.searchParams.get('t') !== null) noteFail(ip);
    return sendLogin(res, u.searchParams.has('bad'));
  }

  // valid token in URL -> set cookie so media/api requests carry it automatically
  const setCookie = tokenOK(u.searchParams.get('t')) && !tokenOK(cookieToken(req));

  try {
    if (p === '/' || p === '/index.html') { const h={...SEC,'Content-Type':'text/html; charset=utf-8'}; if(setCookie) h['Set-Cookie']=cookieStr(); res.writeHead(200,h); return res.end(Buffer.from(INDEX_B64,'base64')); }
    if (p === '/api/meta') return json(res, 200, { root: ROOT, ffmpeg: HAS_FFMPEG, ffprobe: HAS_FFPROBE });
    if (p === '/api/list') return apiList(res, u.searchParams.get('p') || '');
    if (p === '/api/info') return apiInfo(res, u.searchParams.get('p') || '');
    if (p === '/raw') return serveRaw(req, res, u.searchParams.get('p') || '', false);
    if (p === '/download') return serveRaw(req, res, u.searchParams.get('p') || '', true);
    if (p === '/stream') return serveStream(req, res, u.searchParams.get('p') || '', parseFloat(u.searchParams.get('start') || '0'));
    res.writeHead(404, SEC); res.end('not found');
  } catch (e) { res.writeHead(500, SEC); res.end('error'); }
});

function cookieStr() { return `ps_tok=${TOKEN}; Path=/; Max-Age=86400; HttpOnly; SameSite=Strict`; }

function sendLogin(res, bad) {
  res.writeHead(200, { ...SEC, 'Content-Type': 'text/html; charset=utf-8' });
  res.end(`<!doctype html><meta name=viewport content="width=device-width,initial-scale=1">
  <body style="font-family:system-ui;background:#0b0f14;color:#e6edf3;display:grid;place-items:center;height:100vh;margin:0">
  <form method=POST action=/login style="background:#161b22;padding:28px;border-radius:14px;width:280px">
  <h2 style="margin:0 0 12px">ðŸ”’ PocketStream</h2>
  ${bad ? '<p style="color:#f85149;margin:.3em 0">Wrong code</p>' : ''}
  <input name=pin type=password placeholder="Access code" autofocus
   style="width:100%;padding:12px;border-radius:8px;border:1px solid #30363d;background:#0d1117;color:#fff;box-sizing:border-box">
  <button style="width:100%;margin-top:12px;padding:12px;border:0;border-radius:8px;background:#238636;color:#fff;font-size:15px">Unlock</button>
  </form></body>`);
}

async function sendFile(res, file, setCookie) {
  try {
    const data = await fsp.readFile(file);
    const h = { ...SEC, 'Content-Type': MIME[path.extname(file).toLowerCase()] || 'application/octet-stream' };
    if (setCookie) h['Set-Cookie'] = cookieStr();
    res.writeHead(200, h); res.end(data);
  } catch { res.writeHead(404, SEC); res.end('not found'); }
}

async function apiList(res, rel) {
  const dir = safe(rel);
  if (!dir) return json(res, 403, { error: 'forbidden' });
  let st; try { st = await fsp.stat(dir); } catch { return json(res, 404, { error: 'not found' }); }
  if (!st.isDirectory()) return json(res, 400, { error: 'not a dir' });
  const entries = [];
  for (const name of await fsp.readdir(dir)) {
    if (name.startsWith('.')) continue;
    try {
      const s = await fsp.stat(path.join(dir, name));
      const ext = path.extname(name).toLowerCase();
      entries.push({ name, rel: relOf(path.join(dir, name)), dir: s.isDirectory(), size: s.size, kind: s.isDirectory() ? 'dir' : kind(ext) });
    } catch {}
  }
  entries.sort((a, b) => (b.dir - a.dir) || a.name.localeCompare(b.name, undefined, { numeric: true }));
  json(res, 200, { path: relOf(dir), parent: dir === ROOT ? null : relOf(path.dirname(dir)), entries });
}

async function apiInfo(res, rel) {
  const file = safe(rel);
  if (!file) return json(res, 403, { error: 'forbidden' });
  const ext = path.extname(file).toLowerCase();
  const k = kind(ext);
  const info = { kind: k, duration: 0, transcode: false, ffmpeg: HAS_FFMPEG };
  if (k === 'xcode') {
    const pr = probe(file);
    info.duration = pr.duration;
    info.transcode = !(VOK.has(pr.vcodec) && AOK.has(pr.acodec));
    info.vcodec = pr.vcodec; info.acodec = pr.acodec;
  }
  json(res, 200, info);
}

async function serveRaw(req, res, rel, asDownload) {
  const file = safe(rel);
  if (!file) { res.writeHead(403, SEC); return res.end(); }
  let st; try { st = await fsp.stat(file); } catch { res.writeHead(404, SEC); return res.end(); }
  if (st.isDirectory()) { res.writeHead(400, SEC); return res.end(); }
  const ext = path.extname(file).toLowerCase();
  const headers = { ...SEC, 'Content-Type': asDownload ? 'application/octet-stream' : (MIME[ext] || 'application/octet-stream'),
    'Accept-Ranges': 'bytes', 'Cache-Control': 'private, no-store' };
  if (asDownload) headers['Content-Disposition'] = `attachment; filename="${path.basename(file).replace(/"/g, '')}"`;
  const range = req.headers.range;
  if (range) {
    const m = /bytes=(\d*)-(\d*)/.exec(range);
    let start = m[1] ? parseInt(m[1], 10) : 0;
    let end = m[2] ? parseInt(m[2], 10) : st.size - 1;
    if (isNaN(start) || start >= st.size) { res.writeHead(416, { ...SEC, 'Content-Range': `bytes */${st.size}` }); return res.end(); }
    end = Math.min(end, st.size - 1);
    headers['Content-Range'] = `bytes ${start}-${end}/${st.size}`;
    headers['Content-Length'] = end - start + 1;
    res.writeHead(206, headers);
    if (req.method === 'HEAD') return res.end();
    fs.createReadStream(file, { start, end }).pipe(res);
  } else {
    headers['Content-Length'] = st.size;
    res.writeHead(200, headers);
    if (req.method === 'HEAD') return res.end();
    fs.createReadStream(file).pipe(res);
  }
}

function serveStream(req, res, rel, start) {
  const file = safe(rel);
  if (!file) { res.writeHead(403, SEC); return res.end(); }
  if (!fs.existsSync(file) || fs.statSync(file).isDirectory()) { res.writeHead(404, SEC); return res.end(); }
  if (!HAS_FFMPEG) { res.writeHead(501, SEC); return res.end('ffmpeg not installed'); }
  if (activeXcode >= MAX_XCODE) { res.writeHead(503, { ...SEC, 'Retry-After': '5' }); return res.end('server busy â€” too many active streams'); }

  const pr = probe(file);
  const vcopy = VOK.has(pr.vcodec), acopy = AOK.has(pr.acodec);
  const args = [];
  if (start > 0) args.push('-ss', String(start));
  args.push('-i', file, '-c:v', vcopy ? 'copy' : 'libx264');
  if (!vcopy) args.push('-preset', 'veryfast', '-crf', '23', '-pix_fmt', 'yuv420p');
  args.push('-c:a', acopy ? 'copy' : 'aac');
  if (!acopy) args.push('-b:a', '128k');
  args.push('-movflags', 'frag_keyframe+empty_moov+default_base_moof', '-f', 'mp4', 'pipe:1');

  activeXcode++;
  res.writeHead(200, { ...SEC, 'Content-Type': 'video/mp4', 'Cache-Control': 'private, no-store' });
  const ff = spawn('ffmpeg', args, { stdio: ['ignore', 'pipe', 'ignore'] });
  ff.stdout.pipe(res);
  let done = false;
  const cleanup = () => { if (done) return; done = true; activeXcode--; try { ff.kill('SIGKILL'); } catch {} };
  req.on('close', cleanup); res.on('close', cleanup);
  ff.on('exit', cleanup); ff.on('error', () => { cleanup(); try { res.end(); } catch {} });
}

server.listen(PORT, '0.0.0.0', () => {
  const ips = lanIPs();
  const line = 'â”€'.repeat(60);
  console.log('\n' + line + '\n  ðŸ“¡  PocketStream is live (secured)\n' + line);
  console.log('  Sharing : ' + ROOT);
  console.log('  ffmpeg  : ' + (HAS_FFMPEG ? `yes (max ${MAX_XCODE} concurrent transcodes)` : 'NO â†’ mkv/avi download-only'));
  console.log('  Access  : ' + (IS_PIN ? `PIN ${TOKEN}` : 'token below â€” only someone with this link can connect'));
  console.log(line + '\n  Open this EXACT link on the locked PC (token included):');
  if (!ips.length) console.log('    (no network â€” connect the PC to this phone\'s hotspot)');
  for (const ip of ips) console.log(`    â†’  http://${ip}:${PORT}/?t=${TOKEN}`);
  console.log(line);
  console.log('  Anyone on this Wi-Fi WITHOUT the link is blocked. Ctrl+C to stop.\n');
});
