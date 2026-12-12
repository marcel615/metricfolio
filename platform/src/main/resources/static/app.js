/*
 * 화면 상호작용.
 *
 * 저장·수집·실행 같은 같은 화면 안의 작업은 전체 페이지를 다시 불러오지 않는다. data-async 폼과 링크는 요청을 보낸 뒤
 * 서버가 렌더링한 새 화면과 현재 DOM을 비교해 달라진 부분만 고친다. 그래서 스크롤 위치, 입력 중인 값, 펼침 상태,
 * 실행 중인 결과물(iframe)이 그대로 유지된다. JavaScript를 쓸 수 없으면 같은 폼이 기존처럼 전체 이동으로 동작한다.
 */
(() => {
  'use strict';

  let refreshTimer = null;
  let busy = 0;

  // ---- 화면 갱신 -------------------------------------------------------------------------------------------

  const isBlankText = (node) => node.nodeType === Node.TEXT_NODE && node.nodeValue.trim() === '';
  const significant = (parent) => Array.from(parent.childNodes)
    .filter((n) => n.nodeType === Node.ELEMENT_NODE || (n.nodeType === Node.TEXT_NODE && !isBlankText(n)));

  const VALUE_ATTRIBUTES = new Set(['value', 'checked', 'selected']);

  function syncAttributes(current, next) {
    const isControl = ['INPUT', 'SELECT', 'TEXTAREA', 'OPTION'].includes(current.tagName);
    for (const { name, value } of Array.from(next.attributes)) {
      if (current.tagName === 'DETAILS' && name === 'open') { continue; }
      if (isControl && VALUE_ATTRIBUTES.has(name)) { continue; }
      if (current.getAttribute(name) !== value) { current.setAttribute(name, value); }
    }
    for (const { name } of Array.from(current.attributes)) {
      if (current.tagName === 'DETAILS' && name === 'open') { continue; }
      if (isControl && VALUE_ATTRIBUTES.has(name)) { continue; }
      if (!next.hasAttribute(name)) { current.removeAttribute(name); }
    }
  }

  function morphNode(current, next, options) {
    if (current.nodeType !== next.nodeType || current.nodeName !== next.nodeName) {
      current.replaceWith(document.importNode(next, true));
      return;
    }
    if (current.nodeType === Node.TEXT_NODE) {
      if (current.nodeValue !== next.nodeValue) { current.nodeValue = next.nodeValue; }
      return;
    }
    if (options.keepFlash && current.hasAttribute('data-flash')) { return; }
    if (current.isEqualNode(next)) { return; }
    if (current.tagName === 'IFRAME') {
      // 같은 주소의 결과물은 다시 불러오지 않는다. 주소가 바뀐 경우에만 교체한다.
      if (current.getAttribute('src') !== next.getAttribute('src')) { current.replaceWith(document.importNode(next, true)); }
      return;
    }
    syncAttributes(current, next);
    morphChildren(current, next, options);
  }

  function morphChildren(current, next, options) {
    const from = significant(current);
    const to = significant(next);
    if (from.length !== to.length) {
      // 구조가 달라진 가장 안쪽 요소만 통째로 바꾼다.
      current.replaceChildren(...Array.from(next.childNodes).map((n) => document.importNode(n, true)));
      return;
    }
    from.forEach((node, index) => morphNode(node, to[index], options));
  }

  function applyDocument(doc, options = {}) {
    const currentMain = document.querySelector('main');
    const nextMain = doc.querySelector('main');
    if (!currentMain || !nextMain) { return false; }
    const scrollX = window.scrollX;
    const scrollY = window.scrollY;
    // 사용자가 누른 버튼의 화면상 위치를 기준으로 삼는다. 위쪽에 메시지가 생겨도 보던 위치가 밀리지 않는다.
    const anchor = options.anchor && options.anchor.isConnected ? options.anchor : null;
    const anchorTop = anchor ? anchor.getBoundingClientRect().top : null;
    if (doc.title) { document.title = doc.title; }
    if (doc.body.hasAttribute('data-refresh')) {
      document.body.setAttribute('data-refresh', doc.body.getAttribute('data-refresh'));
    } else {
      document.body.removeAttribute('data-refresh');
    }
    morphNode(currentMain, nextMain, options);
    if (anchor && anchor.isConnected) {
      const moved = anchor.getBoundingClientRect().top - anchorTop;
      window.scrollTo(scrollX, window.scrollY + (Math.abs(moved) > 1 ? moved : 0));
    } else if (Math.abs(window.scrollY - scrollY) > 1 || Math.abs(window.scrollX - scrollX) > 1) {
      window.scrollTo(scrollX, scrollY);
    }
    scheduleRefresh();
    return true;
  }

  const parse = (html) => new DOMParser().parseFromString(html, 'text/html');
  const samePage = (url) => {
    const target = new URL(url, window.location.href);
    return target.origin === window.location.origin && target.pathname === window.location.pathname && target.search === window.location.search;
  };
  const flashOf = (doc, tone) => doc.querySelector(`main .flash.${tone}`)?.textContent.trim() || '';

  async function load(url, options = {}) {
    const response = await fetch(url, { headers: { 'X-Requested-With': 'fetch' }, cache: 'no-store', ...options.fetch });
    const html = await response.text();
    return { response, doc: parse(html) };
  }

  // ---- 폼·링크의 비동기 처리 ---------------------------------------------------------------------------------

  function showStatus(form, tone, text) {
    const status = form.querySelector('[data-form-status]');
    if (!status) { return; }
    status.textContent = text;
    status.className = `form-status small ${tone}`;
  }

  async function submitAsync(form, submitter) {
    if (form.dataset.busy) { return; }
    form.dataset.busy = '1';
    busy += 1;
    const controls = Array.from(form.querySelectorAll('button'));
    const wasDisabled = controls.map((b) => b.disabled);
    controls.forEach((b) => { b.disabled = true; });
    const label = submitter?.textContent;
    if (submitter && form.dataset.busyLabel) { submitter.textContent = form.dataset.busyLabel; }
    showStatus(form, 'muted', '');
    try {
      const multipart = (form.getAttribute('enctype') || '').toLowerCase() === 'multipart/form-data';
      const data = new FormData(form);
      const response = await fetch(form.action, {
        method: 'POST',
        headers: { 'X-Requested-With': 'fetch' },
        body: multipart ? data : new URLSearchParams(data),
        redirect: 'follow',
      });
      const doc = parse(await response.text());
      if (response.redirected && !samePage(response.url)) {
        // 다른 화면으로 이동하는 작업(예: 새 실행 준비)은 일반 이동으로 처리한다.
        window.location.assign(response.url);
        return;
      }
      const failure = flashOf(doc, 'bad');
      const success = flashOf(doc, 'good');
      const ok = response.ok && !failure;
      // 거부된 입력(잘못된 JSON 등)은 입력 중이던 값을 지우지 않는다. 성공한 폼만 비운다.
      if (ok && form.hasAttribute('data-reset')) { form.reset(); }
      if (response.ok) { applyDocument(doc, { anchor: submitter || form }); }
      // 갱신으로 폼이 교체되었을 수 있으므로 같은 action의 폼을 다시 찾아 결과를 표시한다.
      const target = form.isConnected ? form : document.querySelector(`form[action="${CSS.escape(form.getAttribute('action'))}"]`);
      if (target) {
        showStatus(target, ok ? 'good' : 'bad', ok ? (success || '완료했습니다.') : (failure || '요청을 처리하지 못했습니다.'));
      }
    } catch (error) {
      showStatus(form, 'bad', '서버에 연결하지 못했습니다. 잠시 후 다시 시도하세요.');
    } finally {
      busy -= 1;
      delete form.dataset.busy;
      if (form.isConnected) {
        controls.forEach((b, i) => { b.disabled = wasDisabled[i]; });
        if (submitter && label !== undefined) { submitter.textContent = label; }
      }
    }
  }

  async function followAsync(link) {
    if (link.dataset.busy) { return; }
    link.dataset.busy = '1';
    busy += 1;
    try {
      const { response, doc } = await load(link.href);
      if (!response.ok || !applyDocument(doc, { anchor: link })) { window.location.assign(link.href); }
    } catch (error) {
      window.location.assign(link.href);
    } finally {
      busy -= 1;
      delete link.dataset.busy;
    }
  }

  // ---- 진행 중 작업의 주기적 갱신 -----------------------------------------------------------------------------

  function scheduleRefresh() {
    clearTimeout(refreshTimer);
    const seconds = Number(document.body.dataset.refresh);
    if (seconds > 0) { refreshTimer = setTimeout(poll, seconds * 1000); }
  }

  async function poll() {
    if (document.hidden || busy > 0) { scheduleRefresh(); return; }
    try {
      const { response, doc } = await load(window.location.href);
      // 일시적인 서버 오류나 다른 화면으로의 이동 응답은 현재 화면을 바꾸지 않는다. 플래시 메시지도 지우지 않는다.
      if (response.ok && !response.redirected) { applyDocument(doc, { keepFlash: true }); return; }
    } catch (error) {
      // 서버가 잠시 응답하지 않으면 다음 주기에 다시 시도한다.
    }
    scheduleRefresh();
  }

  // ---- 일반 상호작용(이벤트 위임: 화면이 갱신되어도 계속 동작) --------------------------------------------------

  document.addEventListener('submit', (event) => {
    const form = event.target;
    if (!(form instanceof HTMLFormElement) || !form.hasAttribute('data-async') || event.defaultPrevented) { return; }
    event.preventDefault();
    submitAsync(form, event.submitter);
  });

  document.addEventListener('click', async (event) => {
    const link = event.target.closest?.('a[data-async]');
    if (link && !event.defaultPrevented && event.button === 0 && !event.metaKey && !event.ctrlKey && !event.shiftKey) {
      event.preventDefault();
      followAsync(link);
      return;
    }
    const button = event.target.closest?.('[data-copy]');
    if (!button) { return; }
    const source = document.querySelector(button.dataset.copy);
    if (!source) { return; }
    const text = source.textContent;
    try {
      await navigator.clipboard.writeText(text);
    } catch {
      const area = document.createElement('textarea');
      area.value = text;
      document.body.appendChild(area);
      area.select();
      document.execCommand('copy');
      area.remove();
    }
    const label = button.dataset.label || button.textContent;
    button.dataset.label = label;
    button.textContent = '복사됨';
    setTimeout(() => { button.textContent = label; }, 1500);
  });

  // 과제만 바꾸고 좌우 비교 대상(실험·회차)은 유지한다. 서버가 같은 실험·회차의 해당 과제 실행을 찾는다.
  document.addEventListener('change', (event) => {
    const el = event.target;
    if (el instanceof Element && el.matches('[data-autosubmit]')) { el.form.submit(); }
  });

  document.addEventListener('DOMContentLoaded', scheduleRefresh);
})();
