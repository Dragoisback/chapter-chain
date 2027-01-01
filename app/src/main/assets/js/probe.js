/*
 * Page probe for Chapter Chain. Evaluated inside the WebView; defines window.__cc.
 *
 * It reads the page. The only clicks it can make are the "Log in" control, the login form's submit
 * button, and a "Next" button that has no link. It never clicks an unlock, buy or CAPTCHA control.
 */
(() => {
  'use strict';
  const VERSION = 1;
  if (window.__cc && window.__cc.version === VERSION) return;

  const SITE = 'https://www.wuxiaworld.com';
  const IDENTITY_HOST = 'identity.wuxiaworld.com';

  // Phrases that only a locked or teaser chapter shows.
  const LOCK_CONTROL = /unlock (this |the )?chapter|unlock with|unlock now|buy (and|&) read|buy (this )?chapter|purchase (this )?chapter|chapter is locked|time until free chapter|unlock more chapters|wait to unlock|subscribe to (read|continue)|read free \(\s*\d+\s*keys?\s*\)/i;
  const LOCK_TEXT = /time until free chapter|this chapter is locked|chapter is locked|unlock this chapter|to (continue reading|read the rest of) this chapter/i;
  // A control whose label matches this is never clicked.
  const SPENDS = /\b(unlock|buy|purchase|karma|vouchers?|keys?|coins?|vip|subscribe|champion|sponsor|redeem|claim|tip|gift|donate)\b|\$/i;

  const doc = () => document;
  const clean = (value) => String(value || '').replace(/\s+/g, ' ').trim();
  const textOf = (el) => clean(el && el.textContent);
  const all = (selector, root) => Array.from((root || document).querySelectorAll(selector));

  function labelOf(el) {
    if (!el) return '';
    const parts = [el.getAttribute('aria-label'), el.getAttribute('title'), el.textContent];
    all('[aria-label], [title], img[alt], svg title', el).forEach((child) => {
      parts.push(child.getAttribute('aria-label'), child.getAttribute('title'), child.getAttribute('alt'));
    });
    return clean(parts.filter(Boolean).join(' '));
  }

  function isShown(el) {
    if (!el || !el.isConnected) return false;
    const style = window.getComputedStyle(el);
    if (style.display === 'none' || style.visibility === 'hidden') return false;
    return el.getClientRects().length > 0;
  }

  function isDisabled(el) {
    return Boolean(el.disabled) || el.getAttribute('aria-disabled') === 'true' ||
      /(^|[\s_-])disabled($|[\s_-])/i.test(typeof el.className === 'string' ? el.className : '');
  }

  // Header, footer, side bar and comments: never part of the chapter itself.
  function isChrome(el) {
    for (let node = el; node && node !== doc().body && node !== doc().documentElement; node = node.parentElement) {
      if (/^(HEADER|FOOTER|NAV|ASIDE)$/.test(node.tagName)) return true;
      const names = `${node.id || ''} ${typeof node.className === 'string' ? node.className : ''}`;
      if (/(^|[\s_-])comments?($|[\s_-])|Comments?(?=[A-Z])|commentList|commentSection/.test(names)) return true;
    }
    return false;
  }

  function pathOf(href) {
    try {
      const url = new URL(href, location.href);
      if (!/(^|\.)wuxiaworld\.com$/i.test(url.hostname)) return null;
      return url.pathname.replace(/\/+$/, '').toLowerCase();
    } catch (error) {
      return null;
    }
  }

  function chapterParts(href) {
    const path = pathOf(href);
    const match = path && /^\/novel\/([^/]+)\/([^/]+)$/.exec(path);
    return match ? { novel: match[1], chapter: match[2] } : null;
  }

  // ---------------------------------------------------------------- hydrated application state

  // Finds the React Query client by walking React's component tree from the root.
  function queryClient() {
    const hosts = [doc().getElementById('root'), doc().getElementById('__next'), doc().getElementById('app'), doc().body]
      .concat(doc().body ? Array.from(doc().body.children) : []);
    for (const host of hosts) {
      if (!host) continue;
      let start = null;
      for (const key of Object.keys(host)) {
        if (key.startsWith('__reactContainer$')) start = host[key];
      }
      if (!start && host._reactRootContainer) {
        const root = host._reactRootContainer._internalRoot || host._reactRootContainer;
        start = root && root.current;
      }
      if (!start) continue;
      const queue = [start.stateNode && start.stateNode.current ? start.stateNode.current : start];
      for (let i = 0; i < queue.length && i < 4000; i++) {
        const fiber = queue[i];
        const props = fiber.memoizedProps;
        for (const candidate of [props && props.client, props && props.value]) {
          if (candidate && typeof candidate.getQueryCache === 'function') return candidate;
        }
        if (fiber.child) queue.push(fiber.child);
        if (fiber.sibling) queue.push(fiber.sibling);
      }
    }
    return null;
  }

  function findChapter(data, slug, budget, depth) {
    if (!data || typeof data !== 'object' || depth > 7 || budget.left-- <= 0) return null;
    const value = (field) => (field && typeof field === 'object' && 'value' in field ? field.value : field);
    if (!Array.isArray(data)) {
      const own = value(data.slug);
      if (typeof own === 'string' && own.toLowerCase() === slug &&
          ('isTeaser' in data || 'relatedChapterInfo' in data || 'content' in data)) {
        return data;
      }
    }
    for (const key of Object.keys(data)) {
      const found = findChapter(data[key], slug, budget, depth + 1);
      if (found) return found;
    }
    return null;
  }

  function ssrState() {
    let state = window.__REACT_QUERY_STATE__;
    if (typeof state === 'string') {
      try {
        state = JSON.parse(state);
      } catch (error) {
        return null;
      }
    }
    return state && typeof state === 'object' ? state : null;
  }

  function appState(chapterSlug) {
    const result = { source: null, found: false, isTeaser: null, hasRelated: false, nextSlug: null, name: null, novelName: null };
    if (!chapterSlug) return result;
    let chapter = null;
    let client = null;
    try {
      client = queryClient();
      if (client) {
        result.source = 'client';
        for (const query of client.getQueryCache().getAll()) {
          chapter = findChapter(query.state && query.state.data, chapterSlug, { left: 4000 }, 0);
          if (chapter) break;
        }
      }
      if (!client) {
        const state = ssrState();
        if (state) {
          result.source = 'ssr';
          chapter = findChapter(state, chapterSlug, { left: 8000 }, 0);
        }
      }
    } catch (error) {
      result.error = String(error);
    }
    if (!chapter) return result;
    const value = (field) => (field && typeof field === 'object' && 'value' in field ? field.value : field);
    result.found = true;
    const teaser = value(chapter.isTeaser);
    result.isTeaser = typeof teaser === 'boolean' ? teaser : null;
    const related = chapter.relatedChapterInfo;
    if (related && typeof related === 'object') {
      result.hasRelated = true;
      const next = related.nextChapter;
      const slug = next && value(next.slug);
      result.nextSlug = typeof slug === 'string' && slug ? slug : null;
    }
    const name = value(chapter.name) || value(chapter.title);
    result.name = typeof name === 'string' ? name : null;
    const novel = chapter.novelInfo && value(chapter.novelInfo.name);
    result.novelName = typeof novel === 'string' ? novel : null;
    return result;
  }

  // ---------------------------------------------------------------- chapter verification

  function contentContainer() {
    const selectors = ['.chapter-content', '#chapter-content', '[class*="chapterContent"]',
      '[class*="ChapterContent"]', '[class*="chapter-content"]', '.fr-view', 'article'];
    const pWeight = (el) => all('p', el).reduce((sum, p) => sum + textOf(p).length, 0);
    const blockWeight = (el) => {
      const divs = all(':scope > div', el).filter((d) => isShown(d) && !isChrome(d));
      const divTotal = divs.reduce((sum, d) => sum + textOf(d).length, 0);
      return divTotal > 0 ? divTotal : (isShown(el) ? textOf(el).length : 0);
    };
    for (const scorer of [pWeight, blockWeight]) {
      for (const selector of selectors) {
        let best = null;
        let bestWeight = 0;
        for (const el of all(selector)) {
          if (isChrome(el)) continue;
          const w = scorer(el);
          if (w > bestWeight) {
            best = el;
            bestWeight = w;
          }
        }
        if (best) return best;
      }
    }
    // No known container: take the element that directly holds the most paragraph (or div-block) text.
    const totals = new Map();
    for (const p of all('p')) {
      if (isChrome(p) || !p.parentElement) continue;
      totals.set(p.parentElement, (totals.get(p.parentElement) || 0) + textOf(p).length);
    }
    if (totals.size === 0) {
      for (const d of all('div')) {
        if (isChrome(d) || !isShown(d) || !d.parentElement || d.children.length > 0) continue;
        const len = textOf(d).length;
        if (len >= 40) totals.set(d.parentElement, (totals.get(d.parentElement) || 0) + len);
      }
    }
    let best = null;
    for (const [el, total] of totals) {
      if (!best || total > totals.get(best)) best = el;
    }
    return best;
  }

  function measure(container) {
    if (!container) return { paragraphs: 0, words: 0 };
    let blocks = all('p', container).filter((el) => textOf(el) && isShown(el));
    if (blocks.length < 3) {
      const divs = all(':scope > div', container).filter((el) => textOf(el) && isShown(el));
      if (divs.length > blocks.length) blocks = divs;
    }
    const words = blocks.reduce((sum, el) => sum + textOf(el).split(' ').length, 0);
    return { paragraphs: blocks.length, words };
  }

  function hasSkeleton(container) {
    if (!container) return false;
    return all('[class*="skeleton" i], .animate-pulse, [aria-busy="true"]', container).some(isShown);
  }

  function jsonLd() {
    const state = { articles: 0, saysFree: false, saysNotFree: false, ok: true };
    const truth = (value) => (value === true || /^true$/i.test(String(value)) ? true
      : value === false || /^false$/i.test(String(value)) ? false : null);
    const note = (value) => {
      if (truth(value) === true) state.saysFree = true;
      if (truth(value) === false) state.saysNotFree = true;
    };
    const visit = (node, depth) => {
      if (!node || typeof node !== 'object' || depth > 6) return;
      if (Array.isArray(node)) {
        node.forEach((child) => visit(child, depth + 1));
        return;
      }
      if (node['@graph']) visit(node['@graph'], depth + 1);
      if ([].concat(node['@type'] || []).includes('Article')) {
        state.articles++;
        note(node.isAccessibleForFree);
        [].concat(node.hasPart || []).forEach((part) => {
          if (part && truth(part.isAccessibleForFree) === false) state.saysNotFree = true;
        });
      }
    };
    for (const script of all('script[type="application/ld+json"]')) {
      try {
        visit(JSON.parse(script.textContent), 0);
      } catch (error) {
        // Unreadable metadata counts as absent.
      }
    }
    state.ok = state.articles === 0 || (state.saysFree && !state.saysNotFree);
    return state;
  }

  function lockMarkers(container) {
    const markers = [];
    if (doc().getElementById('spoiler_teaser')) markers.push('#spoiler_teaser');
    if (all('.shadow-chapter-lock').some(isShown)) markers.push('.shadow-chapter-lock');
    for (const el of all('button, a, [role="button"]')) {
      if (isChrome(el) || !isShown(el)) continue;
      const label = labelOf(el);
      if (/^teaser$/i.test(textOf(el))) markers.push('"Teaser" control');
      else if (label.length < 120 && LOCK_CONTROL.test(label) && !/auto[\s-]*unlock/i.test(label)) {
        markers.push(`control: ${label.slice(0, 60)}`);
      }
    }
    if (all('h1, h2, h3, h4, h5, h6').some((h) => /\(teaser\)/i.test(textOf(h)) && !isChrome(h) && isShown(h))) {
      markers.push('"(Teaser)" heading');
    }
    if (doc().body) {
      const walker = doc().createTreeWalker(doc().body, NodeFilter.SHOW_TEXT);
      for (let node = walker.nextNode(); node; node = walker.nextNode()) {
        const value = clean(node.nodeValue);
        if (value.length < 12 || value.length > 200 || !LOCK_TEXT.test(value)) continue;
        const parent = node.parentElement;
        if (!parent || /^(SCRIPT|STYLE|NOSCRIPT|TEMPLATE)$/.test(parent.tagName) || isChrome(parent)) continue;
        // The story's own paragraphs may say anything.
        if (container && container.contains(parent) && parent.closest('p')) continue;
        if (isShown(parent)) markers.push(`text: ${value.slice(0, 60)}`);
      }
    }
    return Array.from(new Set(markers)).slice(0, 8);
  }

  // ---------------------------------------------------------------- challenges and sign-in

  function challenge() {
    const title = (doc().title || '').toLowerCase();
    if (/just a moment|attention required|verify you are human|checking your browser/.test(title) ||
        doc().querySelector('#challenge-form, #challenge-running, #cf-challenge-running, #challenge-stage, .cf-browser-verification') ||
        window._cf_chl_opt) {
      return { kind: 'cloudflare' };
    }
    const answered = (name) => all(`[name="${name}"]`).some((el) => clean(el.value));
    const widgets = [
      ['iframe[src*="recaptcha/api2/anchor"], iframe[src*="recaptcha/enterprise/anchor"], iframe[src*="recaptcha/api2/bframe"]', 'g-recaptcha-response'],
      ['iframe[src*="hcaptcha.com"], .h-captcha', 'h-captcha-response'],
      ['iframe[src*="challenges.cloudflare.com"], .cf-turnstile', 'cf-turnstile-response'],
    ];
    for (const [selector, response] of widgets) {
      for (const el of all(selector)) {
        // The corner badge of an invisible reCAPTCHA is not a challenge.
        if (el.closest('.grecaptcha-badge') || !isShown(el)) continue;
        const box = el.getBoundingClientRect();
        if (box.width < 100 || box.height < 40 || answered(response)) continue;
        return { kind: 'captcha' };
      }
    }
    return null;
  }

  function control(pattern) {
    return all('button, a, [role="button"], [role="menuitem"]')
      .find((el) => isShown(el) && !isDisabled(el) && pattern.test(textOf(el) || labelOf(el))) || null;
  }

  function hasHydratedUser() {
    const looksLikeUser = (node, budget, depth) => {
      if (!node || typeof node !== 'object' || depth > 5 || budget.left-- <= 0) return false;
      if (!Array.isArray(node)) {
        if (node.isAuthenticated === true) return true;
        const hasIdentity = Boolean(node.userName || node.username || node.email);
        const hasAccountField = Boolean(node.id || node.userId || 'karma' in node || 'vip' in node || 'isVip' in node);
        if (hasIdentity && hasAccountField) return true;
      }
      for (const key of Object.keys(node)) {
        if (looksLikeUser(node[key], budget, depth + 1)) return true;
      }
      return false;
    };
    try {
      const client = queryClient();
      if (client) {
        for (const query of client.getQueryCache().getAll()) {
          if (looksLikeUser(query.state && query.state.data, { left: 1500 }, 0)) return true;
        }
      } else {
        const state = ssrState();
        if (state && looksLikeUser(state, { left: 2500 }, 0)) return true;
      }
    } catch (error) {
      // Ignore inspection errors.
    }
    return false;
  }

  function loginState() {
    let expired = false;
    try {
      for (const key of Object.keys(localStorage)) {
        if (!key.startsWith(`oidc.user:https://${IDENTITY_HOST}`)) continue;
        const user = JSON.parse(localStorage.getItem(key));
        if (!user || !user.access_token) continue;
        if (!user.expires_at || user.expires_at * 1000 > Date.now() || user.refresh_token) return 'in';
        expired = true;
      }
    } catch (error) {
      // Fall through to what the page shows.
    }
    if (control(/^(log ?in|sign ?in|login)$/i)) return 'out';
    if (expired) return 'out';
    try {
      const user = JSON.parse(localStorage.getItem('user') || 'null');
      if (user && (user.userName || user.email || user.id)) return 'in';
    } catch (error) {
      // Not JSON.
    }
    if (hasHydratedUser()) return 'in';
    if (all('a[href="/profile"], a[href^="/manage/"], [data-testid="user-avatar"]').some(isShown)) return 'in';
    return control(/^(log ?out|sign ?out)$/i) ? 'in' : 'unknown';
  }

  function clearStorage() {
    try {
      localStorage.clear();
      sessionStorage.clear();
      return { ok: true };
    } catch (error) {
      return { ok: false, error: String(error) };
    }
  }

  function startLogin() {
    if (location.hostname === IDENTITY_HOST) return { state: 'form_page' };
    const login = control(/^(log ?in|sign ?in|login)$/i);
    if (login) {
      login.click();
      return { state: 'clicked' };
    }
    const profile = doc().querySelector('[aria-label="profile nav" i]');
    if (profile && isShown(profile)) {
      profile.click();
      return { state: 'opened_menu' };
    }
    return { state: 'not_found' };
  }

  function fillLogin(email, password) {
    // The password is typed into the site's own sign-in server and nowhere else.
    if (location.protocol !== 'https:' || location.hostname.toLowerCase() !== IDENTITY_HOST) {
      return { state: 'wrong_host' };
    }
    const user = doc().querySelector('#Username, input[name="Username"], input[type="email"]');
    const pass = doc().querySelector('#Password, input[name="Password"], input[type="password"]');
    if (!user || !pass) return { state: 'no_form' };
    const form = pass.form;
    if (form) {
      const action = new URL(form.getAttribute('action') || location.href, location.href);
      if (action.protocol !== 'https:' || action.hostname.toLowerCase() !== IDENTITY_HOST) {
        return { state: 'wrong_host' };
      }
    }
    const setter = Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype, 'value').set;
    for (const [field, value] of [[user, email], [pass, password]]) {
      field.focus();
      setter.call(field, value);
      field.dispatchEvent(new Event('input', { bubbles: true }));
      field.dispatchEvent(new Event('change', { bubbles: true }));
    }
    const remember = doc().querySelector('input[type="checkbox"][name*="Remember" i]');
    if (remember && !remember.checked) remember.click();
    const buttons = all('button[type="submit"], input[type="submit"], button:not([type])', form || doc())
      .filter((el) => el.value !== 'cancel' && !/cancel/i.test(textOf(el)));
    const submit = buttons.find((el) => el.value === 'login') ||
      buttons.find((el) => /log ?in|sign ?in/i.test(textOf(el) || el.value)) || buttons[0];
    if (!submit) return { state: 'no_submit' };
    submit.click();
    return { state: 'submitted' };
  }

  function loginProblem() {
    const code = doc().querySelector('input[autocomplete="one-time-code"], input[name*="TwoFactor" i], ' +
      'input[name*="VerificationCode" i], input[name*="AuthenticatorCode" i], input[name="Code"], input#Code');
    if (code && isShown(code)) return { kind: 'two_factor' };
    const messages = all('.validation-summary-errors, .field-validation-error, .text-danger, [role="alert"], ' +
      '.alert-danger, .alert-error, .error-message');
    for (const el of messages) {
      const message = textOf(el);
      if (message && isShown(el) && /invalid|incorrect|wrong|not recogni|does(n't| not) match|locked|too many|disabled|suspended/i.test(message)) {
        return { kind: 'invalid_credentials', message: message.slice(0, 200) };
      }
    }
    return null;
  }

  // ---------------------------------------------------------------- next chapter

  function findNext(novelSlug) {
    const novel = String(novelSlug).toLowerCase();
    const here = chapterParts(location.href);
    if (!here || here.novel !== novel) return { status: 'nonav', reason: 'not_a_chapter_of_this_novel' };
    const other = (href) => {
      const parts = chapterParts(href);
      return parts && parts.novel === novel && parts.chapter !== here.chapter ? parts : null;
    };
    const absolute = (href) => new URL(href, location.href).href;
    const found = (url, via) => ({ status: 'found', url, via });

    const state = appState(here.chapter);
    if (state.nextSlug && state.nextSlug.toLowerCase() !== here.chapter) {
      return found(`${SITE}/novel/${novelSlug}/${state.nextSlug}`, `state-${state.source}`);
    }

    for (const el of all('link[rel~="next"], a[rel~="next"]')) {
      if (other(el.getAttribute('href') || '')) return found(absolute(el.getAttribute('href')), 'rel-next');
    }

    const anchors = all('a[href]').filter((a) => !/(^|[\s_-])comments?($|[\s_-])/.test(a.closest('[class]')?.className || ''));
    const isNext = (label) => /\bnext\b/i.test(label) && !/\bprev(ious)?\b/i.test(label);
    const named = anchors.filter((a) => other(a.getAttribute('href')) && isNext(labelOf(a)));
    const nextAnchor = named.find(isShown) || named[0];
    if (nextAnchor) return found(absolute(nextAnchor.getAttribute('href')), 'next-link');

    // A pair of icon-only arrows: the second one is "next".
    let disabledArrow = false;
    const iconOnly = (el) => !textOf(el) && el.querySelector('svg, img, i') && !/\bprev(ious)?\b|\bnext\b/i.test(labelOf(el));
    const parents = new Set(all('a[href], button').filter(iconOnly).map((el) => el.parentElement));
    for (const parent of parents) {
      const slots = Array.from(parent.children).filter((el) => el.matches('a, button') && iconOnly(el));
      if (slots.length !== 2) continue;
      const [first, second] = slots;
      const firstHref = first.getAttribute('href');
      const secondHref = second.getAttribute('href');
      const firstIsChapter = firstHref ? Boolean(chapterParts(firstHref)) : first.tagName === 'BUTTON';
      if (secondHref && other(secondHref) && firstIsChapter) return found(absolute(secondHref), 'arrow-pair');
      if (firstHref && other(firstHref) && isDisabled(second)) disabledArrow = true;
    }

    if (nextButton()) return { status: 'button', via: 'next-button' };

    // No way forward. Only call it "caught up" if the page clearly has chapter navigation.
    const controls = all('a, button, [role="button"]');
    const hasPrevious = controls.some((el) => /\bprev(ious)?\b/i.test(labelOf(el)) &&
      (el.tagName !== 'A' || other(el.getAttribute('href') || '')));
    const hasDisabledNext = controls.some((el) => isDisabled(el) && isNext(labelOf(el)));
    if (state.hasRelated) return { status: 'none', via: `state-${state.source}` };
    if (hasPrevious || hasDisabledNext || disabledArrow) return { status: 'none', via: 'controls' };
    return { status: 'nonav' };
  }

  function nextButton() {
    return all('button, [role="button"], a:not([href])').find((el) => {
      const label = labelOf(el);
      if (!/^(next|next chapter)$/i.test(textOf(el) || clean(el.getAttribute('aria-label')))) return false;
      if (SPENDS.test(label) || isDisabled(el) || !isShown(el)) return false;
      return !el.closest('header, footer, [role="dialog"], [aria-modal="true"]');
    }) || null;
  }

  function clickNext() {
    const button = nextButton();
    if (!button) return { clicked: false };
    button.click();
    return { clicked: true };
  }

  // ---------------------------------------------------------------- snapshots and waiting

  function chapterInfo() {
    const here = chapterParts(location.href);
    const state = appState(here && here.chapter);
    let title = state.name;
    if (!title) {
      const heading = all('h1, h2, h3, h4, h5').find((h) => /\bchapter\b/i.test(textOf(h)) && !isChrome(h) && isShown(h));
      title = heading ? textOf(heading) : null;
    }
    let novelTitle = state.novelName;
    if (!novelTitle && here) {
      const crumb = all('a[href]').find((a) => pathOf(a.getAttribute('href')) === `/novel/${here.novel}` &&
        textOf(a).length > 1 && !/^(novel|back|index|table of contents|toc|chapters?)$/i.test(textOf(a)));
      novelTitle = crumb ? textOf(crumb) : null;
    }
    return { title: title && title.slice(0, 200), novelTitle: novelTitle && novelTitle.slice(0, 200) };
  }

  function snapshot(config) {
    const options = config || {};
    const here = chapterParts(location.href);
    const container = contentContainer();
    const size = measure(container);
    const skeleton = hasSkeleton(container);
    const ld = jsonLd();
    const state = appState(here && here.chapter);
    const locks = lockMarkers(container);
    const blocked = challenge();
    const reasons = [];
    if (options.expectedPath && pathOf(location.href) !== options.expectedPath) reasons.push('wrong_page');
    if (doc().readyState === 'loading') reasons.push('still_loading');
    const confirmedUnlocked = locks.length === 0 &&
      ((ld.articles > 0 && ld.saysFree && !ld.saysNotFree) || state.isTeaser === false);
    const minParagraphs = confirmedUnlocked ? 1 : 3;
    const minWords = confirmedUnlocked ? Math.min(options.minWords || 250, 20) : (options.minWords || 250);
    if (!container) reasons.push('no_content_container');
    else if (size.paragraphs < minParagraphs || size.words < minWords) reasons.push('content_too_short');
    if (skeleton) reasons.push('loading_skeleton');
    if (!ld.ok) reasons.push('metadata_not_free');
    if (state.isTeaser === true) reasons.push('state_is_teaser');
    if (locks.length) reasons.push('lock_marker');
    if (blocked) reasons.push('challenge');
    return {
      ready: reasons.length === 0,
      timedOut: false,
      reasons,
      url: location.href,
      title: doc().title,
      readyState: doc().readyState,
      visibility: doc().visibilityState,
      paragraphs: size.paragraphs,
      words: size.words,
      skeleton,
      jsonLd: ld,
      reactQuery: { source: state.source, found: state.found, isTeaser: state.isTeaser },
      lockMarkers: locks,
      challenge: blocked,
      loginState: loginState(),
    };
  }

  let waiter = null;

  function stopWaiter() {
    if (!waiter) return;
    clearInterval(waiter.timer);
    if (waiter.observer) waiter.observer.disconnect();
    waiter = null;
  }

  // Reports once through CCBridge: when the chapter has stayed verifiably unlocked, or on timeout.
  function startWaiter(token, config) {
    stopWaiter();
    const self = { startedAt: Date.now(), readySince: null, lastRun: 0 };
    const evaluate = () => {
      if (waiter !== self) return;
      const now = Date.now();
      if (now - self.lastRun < 200) return;
      self.lastRun = now;
      let result;
      try {
        result = snapshot(config);
      } catch (error) {
        result = { ready: false, timedOut: false, reasons: ['probe_error'], error: String(error && error.stack || error) };
      }
      if (result.ready) {
        if (self.readySince === null) self.readySince = now;
      } else {
        self.readySince = null;
      }
      const stable = result.ready && now - self.readySince >= (config.stableMs || 0);
      const late = now - self.startedAt >= config.timeoutMs;
      if (!stable && !late) return;
      if (!stable) {
        result.ready = false;
        result.timedOut = true;
      }
      stopWaiter();
      window.CCBridge.report(token, JSON.stringify(result));
    };
    waiter = self;
    self.evaluate = evaluate;
    self.observer = new MutationObserver(evaluate);
    self.observer.observe(doc().documentElement, { childList: true, subtree: true, attributes: true, characterData: true });
    self.timer = setInterval(evaluate, 250);
    evaluate();
    return { started: true };
  }

  // Lets the app drive the waiter if the page's own timers are being throttled.
  function tick() {
    if (!waiter) return { waiting: false };
    waiter.evaluate();
    return { waiting: waiter !== null };
  }

  window.__cc = {
    version: VERSION,
    snapshot,
    startWaiter,
    stopWaiter,
    tick,
    findNext,
    clickNext,
    chapterInfo,
    challenge: () => challenge(),
    loginState: () => ({ state: loginState() }),
    loginProblem: () => loginProblem(),
    clearStorage,
    startLogin,
    fillLogin,
    pageInfo: () => ({ host: location.hostname, path: pathOf(location.href), readyState: doc().readyState }),
  };
})();
