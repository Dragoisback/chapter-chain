#!/usr/bin/env python3
"""Runs assets/js/probe.js in headless Chromium against mock pages.

These pages are imitations built from the app's assumptions about the site, not copies of it. When
the real site behaves differently, add a page here that reproduces it, then fix probe.js.

    pip install playwright && playwright install chromium
    python tools/probe_test.py
"""
import json
import os
import pathlib
import sys

from playwright.sync_api import sync_playwright

PROBE = (pathlib.Path(__file__).resolve().parent.parent / "app/src/main/assets/js/probe.js").read_text()
SITE = "https://www.wuxiaworld.com"
NOVEL = SITE + "/novel/x/"

SENTENCE = "The old cultivator watched the mountain and counted the slow breaths of the sleeping beast. "


def paragraphs(count, repeat=4):
    return "".join(f"<p>{SENTENCE * repeat}</p>" for _ in range(count))


def ld(value, wrap=None):
    node = {"@type": "Article", "isAccessibleForFree": value}
    data = wrap(node) if wrap else node
    return f'<script type="application/ld+json">{json.dumps(data)}</script>'


def page(body, head="", title="Chapter 2 - X - WuxiaWorld"):
    return f"<!doctype html><html><head><title>{title}</title>{head}</head><body>{body}</body></html>"


PREV = '<a href="/novel/x/x-chapter-1">Previous Chapter</a>'
NEXT = '<a href="/novel/x/x-chapter-3">Next Chapter</a>'
CONTENT = f'<div class="chapter-content">{paragraphs(8)}</div>'
GOOD = page(
    f'<header><a href="/">Home</a></header><main><h4>Chapter 2: The Beast</h4>'
    f'<a href="/novel/x">The X Saga</a>{PREV}{NEXT}{CONTENT}</main>',
    head=ld(True),
)


def fiber(chapter):
    """Mimics React 18: the root element holds a fiber whose subtree has the QueryClientProvider."""
    return f"""<div id="root">{CONTENT}</div><script>
      const data = {{ item: {json.dumps(chapter)} }};
      const client = {{ getQueryCache: () => ({{ getAll: () => [{{ state: {{ data }} }}] }}) }};
      document.getElementById('root')['__reactContainer$t'] = {{ child: {{ memoizedProps: {{}}, child:
        {{ memoizedProps: {{ client }} }} }} }};
    </script>"""


failures = []
passed = 0


def check(name, condition, detail=""):
    global passed
    if condition:
        passed += 1
    else:
        failures.append(f"{name}: {detail}")


def main():
    with sync_playwright() as p:
        options = {"args": ["--no-proxy-server", "--host-resolver-rules=MAP * ~NOTFOUND"]}
        if os.environ.get("CHROME_PATH"):
            options["executable_path"] = os.environ["CHROME_PATH"]
        browser = p.chromium.launch(**options)
        context = browser.new_context(viewport={"width": 412, "height": 915}, is_mobile=True)
        context.add_init_script(
            "window.__reports=[];window.__clicks=[];"
            "window.CCBridge={report:(t,j)=>window.__reports.push([t,JSON.parse(j)])};"
        )
        tab = context.new_page()
        current = {"html": ""}
        tab.route("**/*", lambda route: route.fulfill(status=200, content_type="text/html", body=current["html"])
                  if route.request.resource_type == "document" else route.fulfill(status=200, body=""))

        def load(html, url=NOVEL + "x-chapter-2"):
            current["html"] = html
            tab.goto("about:blank")
            tab.goto(url)
            tab.evaluate("try{localStorage.clear()}catch(e){}")
            tab.evaluate(PROBE)

        def snap(html, **kw):
            load(html, **kw)
            return tab.evaluate("window.__cc.snapshot({expectedPath:'/novel/x/x-chapter-2', minWords:250})")

        def find(html, **kw):
            load(html, **kw)
            return tab.evaluate("window.__cc.findNext('x')")

        # ---- verification
        s = snap(GOOD)
        check("unlocked chapter is ready", s["ready"], s["reasons"])
        check("word count", s["words"] > 250 and s["paragraphs"] == 8, s)

        teaser = page(
            f'<main><h4>Chapter 2 (Teaser)</h4>{PREV}{NEXT}<div class="chapter-content">{paragraphs(3, 3)}</div>'
            f'<div id="spoiler_teaser"></div><button>Teaser</button></main>', head=ld(False))
        s = snap(teaser)
        check("teaser is refused", not s["ready"] and {"content_too_short", "lock_marker", "metadata_not_free"}
              <= set(s["reasons"]), s["reasons"])

        for label in ["UNLOCK WITH 1 KEY", "BUY AND READ", "Read Free (1 Key)", "Unlock this chapter"]:
            s = snap(page(f"<main>{CONTENT}<button>{label}</button></main>", head=ld(True)))
            check(f"lock button '{label}'", s["reasons"] == ["lock_marker"], s["reasons"])

        s = snap(page(f"<main>{CONTENT}<div>Time Until Free Chapter</div></main>"))
        check("lock text", s["reasons"] == ["lock_marker"], s["reasons"])

        s = snap(page(f'<main>{CONTENT}<div class="shadow-chapter-lock">locked</div></main>'))
        check("shadow lock", s["reasons"] == ["lock_marker"], s["reasons"])

        harmless = page(
            f'<main><label><input type="checkbox">Enable Auto Unlock</label><button>Auto unlock chapters</button>'
            f'<div class="chapter-content">{paragraphs(8)}<p>The door said this chapter is locked, he laughed.</p>'
            f'</div><div class="comments-section"><button>Unlock this chapter</button></div></main>'
            f'<footer><a href="/x">Unlock more chapters</a></footer>'
            f'<div style="display:none"><button>BUY AND READ</button></div>')
        s = snap(harmless)
        check("no false lock markers", s["ready"], (s["reasons"], s["lockMarkers"]))

        s = snap(page(f'<main><div class="chapter-content"><div class="skeleton-line"></div>{paragraphs(8)}'
                      f'</div></main>'))
        check("skeleton", s["reasons"] == ["loading_skeleton"], s["reasons"])

        s = snap(page(f'<main><div class="chapter-content"></div></main>'))
        check("empty page", not s["ready"], s["reasons"])

        s = snap(page(f"<main>{paragraphs(8)}</main>"))
        check("unknown container", s["ready"], s["reasons"])

        div_blocks = "".join(f"<div>{SENTENCE * 4}</div>" for _ in range(8))
        s = snap(page(f'<main><div class="chapter-content">{div_blocks}</div></main>', head=ld(True)))
        check("div-only chapter layout", s["ready"] and s["paragraphs"] == 8, s)

        short_free = page(f'<main><div class="chapter-content"><p>{SENTENCE * 2}</p></div></main>', head=ld(True))
        s = snap(short_free)
        check("short explicitly-free chapter is ready", s["ready"], s["reasons"])

        s = snap(page(CONTENT, head=ld("True", lambda n: {"@graph": [{"@type": "WebPage"}, n]})))
        check("@graph and string True", s["ready"] and s["jsonLd"]["articles"] == 1, s["jsonLd"])
        s = snap(page(CONTENT, head=ld(True, lambda n: [n, {"@type": ["Article"], "isAccessibleForFree": False}])))
        check("any false wins", s["reasons"] == ["metadata_not_free"], s["reasons"])
        s = snap(page(CONTENT, head=ld(None)))
        check("article without the flag is not confirmed", s["reasons"] == ["metadata_not_free"], s["reasons"])

        s = snap(GOOD, url=NOVEL + "x-chapter-9")
        check("wrong page", s["reasons"] == ["wrong_page"], s["reasons"])

        chapter = {"slug": "x-chapter-2", "isTeaser": False, "name": "Chapter 2: Data",
                   "relatedChapterInfo": {"nextChapter": {"slug": "x-chapter-3"}}}
        s = snap(page(fiber(chapter)))
        check("live state read", s["ready"] and s["reactQuery"] == {"source": "client", "found": True,
              "isTeaser": False}, (s["reasons"], s["reactQuery"]))
        s = snap(page(fiber(dict(chapter, isTeaser=True))))
        check("live teaser flag", s["reasons"] == ["state_is_teaser"], s["reasons"])

        # ---- next chapter
        target = NOVEL + "x-chapter-3"
        r = find(GOOD)
        check("next link", r == {"status": "found", "url": target, "via": "next-link"}, r)
        r = find(page(fiber(chapter)))
        check("next from live state", r == {"status": "found", "url": target, "via": "state-client"}, r)
        ssr = json.dumps({"queries": [{"state": {"data": {"item": chapter}}}]})
        r = find(page(CONTENT + f"<script>window.__REACT_QUERY_STATE__ = {json.dumps(ssr)}</script>"))
        check("next from server state", r.get("url") == target and r.get("via") == "state-ssr", r)
        r = find(page(CONTENT, head='<link rel="next" href="/novel/x/x-chapter-3">'))
        check("link rel=next", r.get("url") == target and r.get("via") == "rel-next", r)
        r = find(page(f'<a href="/novel/x/x-chapter-3" aria-label="Next chapter"><svg width="9" height="9">'
                      f'</svg></a>{CONTENT}'))
        check("aria-labelled arrow", r.get("url") == target, r)
        icon = '<svg width="9" height="9"></svg>'
        r = find(page(f'<div><a href="/novel/x/x-chapter-1">{icon}</a><a href="/novel/x/x-chapter-3">{icon}</a>'
                      f'</div>{CONTENT}'))
        check("unlabelled arrow pair", r.get("url") == target and r.get("via") == "arrow-pair", r)
        r = find(page(f'<a href="/novel/y/y-chapter-3">Next</a>{PREV}{CONTENT}'))
        check("other novel's link ignored", r["status"] == "none", r)

        r = find(page(PREV + CONTENT))
        check("latest chapter: previous only", r == {"status": "none", "via": "controls"}, r)
        r = find(page(f'<div><a href="/novel/x/x-chapter-1">{icon}</a><button disabled>{icon}</button></div>'
                      f'{CONTENT}'))
        check("latest chapter: disabled arrow", r["status"] == "none", r)
        r = find(page(f'<button disabled>Next Chapter</button>{CONTENT}'))
        check("latest chapter: disabled next", r["status"] == "none", r)
        r = find(page(fiber(dict(chapter, relatedChapterInfo={}))))
        check("latest chapter: state has no next", r == {"status": "none", "via": "state-client"}, r)
        r = find(page(f'<a href="/novel/x">The X Saga</a>{CONTENT}'))
        check("no navigation at all", r == {"status": "nonav"}, r)
        r = find(page("<h1>Page not found</h1>"), url=SITE + "/novel/x")
        check("not a chapter", r["status"] == "nonav", r)

        button = page(f'{PREV}<button onclick="window.__clicks.push(1)">Next</button>{CONTENT}')
        r = find(button)
        check("next button detected", r["status"] == "button", r)
        check("next button clicked", tab.evaluate("window.__cc.clickNext()")["clicked"]
              and tab.evaluate("window.__clicks.length") == 1)
        for html in [
            '<button onclick="window.__clicks.push(1)">Unlock next chapter</button>',
            '<button aria-label="Buy next chapter with Karma" onclick="window.__clicks.push(1)">Next</button>',
            '<div role="dialog"><button onclick="window.__clicks.push(1)">Next</button></div>',
            '<button onclick="window.__clicks.push(1)">Next<img alt="1 key"></button>',
        ]:
            load(page(PREV + CONTENT + html))
            clicked = tab.evaluate("window.__cc.clickNext()")["clicked"]
            check(f"never clicks: {html[:60]}", not clicked and tab.evaluate("window.__clicks.length") == 0)

        # ---- waiter
        def wait_report(html, timeout_ms=4000, stable_ms=600):
            load(html)
            tab.evaluate("window.__cc.startWaiter('tok', {expectedPath:'/novel/x/x-chapter-2', minWords:250,"
                         f" stableMs:{stable_ms}, timeoutMs:{timeout_ms}}})")
            tab.wait_for_function("window.__reports.length > 0", timeout=timeout_ms + 3000)
            tab.wait_for_timeout(400)
            return tab.evaluate("window.__reports")

        reports = wait_report(GOOD)
        check("waiter reports ready once", len(reports) == 1 and reports[0][0] == "tok"
              and reports[0][1]["ready"], reports)
        reports = wait_report(teaser, timeout_ms=1200)
        check("waiter times out on a teaser", len(reports) == 1 and reports[0][1]["timedOut"]
              and not reports[0][1]["ready"] and reports[0][1]["lockMarkers"], reports)
        late = page('<div class="chapter-content" id="c"></div><script>setTimeout(() => {'
                    f' document.getElementById("c").innerHTML = {json.dumps(paragraphs(8))} }}, 900)</script>')
        reports = wait_report(late)
        check("waiter waits for hydration", reports[0][1]["ready"], reports)
        relock = page(f'<main id="m">{CONTENT}</main><script>setTimeout(() => {{ const b = document.createElement("button");'
                      f'b.textContent = "BUY AND READ"; document.getElementById("m").appendChild(b) }}, 300)</script>')
        reports = wait_report(relock, timeout_ms=1500, stable_ms=800)
        check("a late paywall resets the stability window", not reports[0][1]["ready"], reports)

        # ---- challenges
        def challenge(html, url=NOVEL + "x-chapter-2"):
            load(html, url=url)
            r = tab.evaluate("window.__cc.challenge()")
            return r and r["kind"]

        check("cloudflare page", challenge(page("", title="Just a moment...")) == "cloudflare")
        widget = '<iframe src="https://www.google.com/recaptcha/api2/anchor?k=1" width="304" height="78"></iframe>'
        check("visible captcha", challenge(page(widget)) == "captcha")
        check("answered captcha", challenge(page(widget + '<textarea name="g-recaptcha-response">ok</textarea>')) is None)
        check("invisible badge", challenge(page(f'<div class="grecaptcha-badge">{widget}</div>')) is None)
        check("normal page", challenge(GOOD) is None)

        # ---- sign-in
        def state(html, storage=None):
            load(html, url=SITE + "/")
            if storage:
                for key, value in storage.items():
                    tab.evaluate("([k, v]) => localStorage.setItem(k, v)", [key, json.dumps(value)])
            return tab.evaluate("window.__cc.loginState()")["state"]

        oidc = "oidc.user:https://identity.wuxiaworld.com:wuxiaworld_spa"
        check("token means signed in", state(page(""), {oidc: {"access_token": "a", "expires_at": 4e9}}) == "in")
        check("expired token", state(page(""), {oidc: {"access_token": "a", "expires_at": 1}}) == "out")
        check("log in button", state(page("<button>Log in</button>")) == "out")
        check("blank page", state(page("")) == "unknown")
        check("user key", state(page(""), {"user": {"userName": "me"}}) == "in")
        check("profile link means signed in", state(page('<a href="/profile">Me</a>')) == "in")
        hydrated_user = '''<div id="root"></div><script>
          const data = { user: { id: 42, userName: "cultivator" } };
          const client = { getQueryCache: () => ({ getAll: () => [{ state: { data } }] }) };
          document.getElementById('root')['__reactContainer$u'] = { child: { memoizedProps: { client } } };
        </script>'''
        check("hydrated react query user means signed in", state(page(hydrated_user)) == "in")

        load(page('<button onclick="window.__clicks.push(\'login\')">Log In</button>'), url=SITE + "/")
        check("start login clicks Log in", tab.evaluate("window.__cc.startLogin()")["state"] == "clicked"
              and tab.evaluate("window.__clicks") == ["login"])

        form = page("""<form method="post" action="/Account/Login" onsubmit="event.preventDefault();
            window.__clicks.push(event.submitter.value)">
            <input id="Username" name="Username"><input id="Password" name="Password" type="password">
            <input type="checkbox" id="Remember" name="RememberLogin">
            <button type="submit" name="button" value="cancel">Cancel</button>
            <button type="submit" name="button" value="login">Log In</button></form>
            <script>window.__events=[];document.addEventListener('input',e=>__events.push(e.target.id))</script>""")
        identity = "https://identity.wuxiaworld.com/Account/Login"
        load(form, url=identity)
        r = tab.evaluate("([e, p]) => window.__cc.fillLogin(e, p)", ["me@example.com", "p'\"w\\d"])
        check("login submitted", r["state"] == "submitted" and tab.evaluate("window.__clicks") == ["login"], r)
        filled = tab.evaluate("[Username.value, Password.value, Remember.checked, window.__events]")
        check("fields filled", filled == ["me@example.com", "p'\"w\\d", True, ["Username", "Password", "Remember"]],
              filled)

        load(form, url=SITE + "/")
        r = tab.evaluate("window.__cc.fillLogin('a@b.co', 'pw')")
        check("never types the password on another host", r["state"] == "wrong_host"
              and tab.evaluate("Password.value") == "", r)
        load(form.replace('action="/Account/Login"', 'action="https://evil.example/x"'), url=identity)
        r = tab.evaluate("window.__cc.fillLogin('a@b.co', 'pw')")
        check("refuses a foreign form action", r["state"] == "wrong_host" and tab.evaluate("Password.value") == "", r)

        def problem(html):
            load(page(html), url=identity)
            r = tab.evaluate("window.__cc.loginProblem()")
            return r and r["kind"]

        check("bad password", problem('<div class="validation-summary-errors"><ul><li>Invalid username or password'
                                      '</li></ul></div>') == "invalid_credentials")
        check("two factor", problem('<input name="TwoFactorCode">') == "two_factor")
        check("no problem", problem("<p>Welcome</p>") is None)

        load(GOOD)
        info = tab.evaluate("window.__cc.chapterInfo()")
        check("chapter info", info == {"title": "Chapter 2: The Beast", "novelTitle": "The X Saga"}, info)

        browser.close()

    print(f"{passed} passed, {len(failures)} failed")
    for failure in failures:
        print("FAIL", failure)
    sys.exit(1 if failures else 0)


if __name__ == "__main__":
    main()
