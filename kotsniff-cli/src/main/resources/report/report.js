(function () {
  'use strict';

  function $(id) { return document.getElementById(id); }
  function all(selector, root) { return Array.prototype.slice.call((root || document).querySelectorAll(selector)); }

  // ------------------------------------------------------------------ theme

  $('themeBtn').addEventListener('click', function () {
    var theme = document.documentElement.dataset.theme === 'dark' ? 'light' : 'dark';
    document.documentElement.dataset.theme = theme;
    try { localStorage.setItem('kotsniff-theme', theme); } catch (e) { /* storage may be blocked */ }
  });
  $('helpBtn').addEventListener('click', function () { $('help').showModal(); });

  // ------------------------------------------------------------------ state

  var items = all('.item');
  var panels = all('.file-panel');
  var groupsEl = $('groups');
  var explorer = $('explorer');
  var search = $('search');
  var ruleFilter = $('ruleFilter');
  var severityFilter = $('severityFilter');
  var reasonFilter = $('reasonFilter');
  var groupBy = $('groupBy');
  var arrow = $('arrow').content.firstElementChild;
  var kind = 'finding';
  var visible = [];
  var groups = [];
  var current = null;
  var fileOnly = '';
  var lastOfKind = {};

  // Items that start at each line, to select them from the code.
  var byPlace = {};
  items.forEach(function (item) {
    var key = item.dataset.file + ':' + item.dataset.start;
    (byPlace[key] = byPlace[key] || []).push(item);
  });

  // ------------------------------------------------------------------- list

  function matches(item, query) {
    var data = item.dataset;
    return data.kind === kind &&
      (!ruleFilter.value || data.rule === ruleFilter.value) &&
      (kind !== 'finding' || !severityFilter.value || data.severity === severityFilter.value) &&
      (kind !== 'excluded' || !reasonFilter.value || data.reason === reasonFilter.value) &&
      (!fileOnly || data.file === fileOnly) &&
      (!query || data.search.indexOf(query) !== -1);
  }

  function groupHead(item, size) {
    var byRule = groupBy.value === 'rule';
    var path = item.dataset.path.replace(/\\/g, '/');
    var slash = path.lastIndexOf('/');
    var button = document.createElement('button');
    var name = document.createElement('span');
    var title = document.createElement('b');
    var count = document.createElement('span');
    button.type = 'button';
    button.className = 'group-head';
    name.className = 'group-name';
    title.textContent = byRule ? item.dataset.ruleName : path.slice(slash + 1);
    name.appendChild(title);
    if (!byRule) {
      var folder = document.createElement('small');
      folder.textContent = path.slice(0, Math.max(slash, 0));
      name.appendChild(folder);
      button.title = path;
    }
    count.className = 'count';
    count.textContent = size;
    button.append(arrow.cloneNode(true), name, count);
    return button;
  }

  function setOpen(group, open) {
    group.body.hidden = !open;
    group.head.setAttribute('aria-expanded', String(open));
  }

  function anyClosed() { return groups.some(function (group) { return group.body.hidden; }); }

  function labelExpand() { $('expandBtn').textContent = anyClosed() ? 'Expand all' : 'Collapse all'; }

  function isFiltered() {
    return Boolean(search.value || ruleFilter.value || fileOnly ||
      (kind === 'finding' ? severityFilter.value : reasonFilter.value));
  }

  function clearFilters() {
    search.value = '';
    fileOnly = '';
    [ruleFilter, severityFilter, reasonFilter].forEach(function (select) { select.value = ''; });
  }

  function render() {
    var query = search.value.trim().toLowerCase();
    var byRule = groupBy.value === 'rule';
    var index = new Map();
    items.forEach(function (item) {
      if (!matches(item, query)) { return; }
      var key = byRule ? item.dataset.rule : item.dataset.file;
      if (!index.has(key)) { index.set(key, []); }
      index.get(key).push(item);
    });
    groups = [];
    visible = [];
    var fragment = document.createDocumentFragment();
    index.forEach(function (members) {
      var group = { head: groupHead(members[0], members.length), body: document.createElement('div'), items: members };
      members.forEach(function (item) { group.body.appendChild(item); visible.push(item); });
      group.head.addEventListener('click', function () { setOpen(group, group.body.hidden); labelExpand(); });
      setOpen(group, query !== '' || index.size === 1);
      fragment.append(group.head, group.body);
      groups.push(group);
    });
    groupsEl.replaceChildren(fragment);
    groupsEl.classList.toggle('by-rule', byRule);
    severityFilter.hidden = kind !== 'finding';
    reasonFilter.hidden = kind !== 'excluded';
    [ruleFilter, severityFilter, reasonFilter].forEach(function (select) { select.classList.toggle('set', select.value !== ''); });
    var total = items.filter(function (item) { return item.dataset.kind === kind; }).length;
    $('listCount').textContent = visible.length === total ? total + ' in total' : visible.length + ' of ' + total;
    $('clearBtn').hidden = !isFiltered();
    $('none').hidden = visible.length > 0;
    $('noneText').textContent = total === 0 ? 'There is nothing to show here.' : 'Nothing matches these filters.';
    $('noneClear').hidden = total === 0;
  }

  /** Applies the filters and keeps the selection when it is still visible. */
  function refresh() {
    render();
    select(visible.indexOf(current) !== -1 ? current : visible[0] || null, 'replace');
  }

  // ----------------------------------------------------------------- reader

  function scrollCode(wrap, first, last) {
    var height = last.offsetTop + last.offsetHeight - first.offsetTop;
    var margin = height < wrap.clientHeight ? (wrap.clientHeight - height) / 2 : first.offsetHeight * 2;
    wrap.scrollTop = Math.max(0, first.offsetTop - margin);
    wrap.scrollLeft = 0;
  }

  function showFile(file) {
    panels.forEach(function (panel) { panel.hidden = panel.dataset.file !== file; });
    return $('file-' + file);
  }

  function linesOf(panel, start, end) {
    return all('.line', panel).filter(function (line) { return +line.dataset.line >= start && +line.dataset.line <= end; });
  }

  function select(item, history) {
    if (current) {
      current.removeAttribute('aria-current');
      $('d' + current.dataset.idx).hidden = true;
      all('.line.active, .line.jumped', $('file-' + current.dataset.file)).forEach(function (line) { line.classList.remove('active'); });
    }
    clearJump();
    current = item;
    $('readerEmpty').hidden = item !== null;
    $('copyBtn').hidden = item === null;
    $('expandBtn').hidden = item === null;
    var position = visible.indexOf(item);
    $('pos').textContent = item ? (position + 1) + ' of ' + visible.length : '0 of 0';
    $('prevBtn').disabled = position <= 0;
    $('nextBtn').disabled = position === -1 || position === visible.length - 1;
    if (!item) {
      showFile(null);
      $('where').textContent = '';
      writeAddress('#' + kind, history);
      return;
    }
    lastOfKind[kind] = item;
    item.setAttribute('aria-current', 'true');
    groups.forEach(function (group) { if (group.items.indexOf(item) !== -1) { setOpen(group, true); } });
    labelExpand();
    var detail = $('d' + item.dataset.idx);
    detail.hidden = false;
    detail.scrollTop = 0;
    showPlace(item.dataset.path, item.dataset.start);
    var panel = showFile(item.dataset.file);
    var lines = linesOf(panel, +item.dataset.start, +item.dataset.end);
    lines.forEach(function (line) { line.classList.add('active'); });
    if (lines.length) { scrollCode(panel.querySelector('.code-wrap'), lines[0], lines[lines.length - 1]); }
    reveal(item);
    writeAddress('#' + kind + '-' + item.dataset.idx, history);
  }

  /** Scrolls only the list; scrollIntoView could hide the item behind the sticky group title. */
  function reveal(item) {
    var box = item.getBoundingClientRect();
    var pane = groupsEl.getBoundingClientRect();
    var title = groups.length ? groups[0].head.offsetHeight : 0;
    if (box.top < pane.top + title) {
      groupsEl.scrollTop += box.top - pane.top - title;
    } else if (box.bottom > pane.bottom) {
      groupsEl.scrollTop += box.bottom - pane.bottom;
    }
  }

  function step(delta) {
    var next = visible[visible.indexOf(current) + delta];
    if (next) { select(next, 'replace'); }
  }

  /** First item of the next or previous group. */
  function stepGroup(delta) {
    var at = groups.findIndex(function (group) { return group.items.indexOf(current) !== -1; });
    if (groups[at + delta]) { select(groups[at + delta].items[0], 'replace'); }
  }

  function showPlace(path, line) {
    $('where').textContent = path + ':' + line;
    $('where').title = $('where').textContent;
  }

  function clearJump() {
    all('.line.jumped').forEach(function (line) { line.classList.remove('jumped'); });
  }

  function jump(file, start, end) {
    var panel = showFile(file);
    clearJump();
    var lines = linesOf(panel, start, end);
    if (!lines.length) { return; }
    lines.forEach(function (line) { line.classList.add('jumped'); });
    scrollCode(panel.querySelector('.code-wrap'), lines[0], lines[lines.length - 1]);
  }

  // ------------------------------------------------------------- navigation

  function writeAddress(hash, how) {
    if (how === 'none' || location.hash === hash) { return; }
    // Browsers limit how often the address changes; when a key is held down, some of them throw.
    try {
      window.history[how === 'push' ? 'pushState' : 'replaceState'](null, '', hash);
    } catch (e) { /* the address stays behind until the next change */ }
  }

  function showPage(page) {
    $('overview').hidden = page !== 'overview';
    explorer.hidden = page === 'overview';
    all('.tabs button').forEach(function (tab) {
      if (tab.dataset.page === page) { tab.setAttribute('aria-current', 'page'); } else { tab.removeAttribute('aria-current'); }
    });
    if (page !== 'overview') { kind = page; }
  }

  function openOverview(history) {
    showPage('overview');
    writeAddress('#overview', history);
  }

  function openList(page, item, history) {
    showPage(page);
    render();
    var wanted = item || lastOfKind[page];
    explorer.classList.toggle('reading', Boolean(item));
    select(visible.indexOf(wanted) !== -1 ? wanted : visible[0] || null, history);
  }

  /** Opens what the address says: `#finding`, `#finding-12`, `#excluded-30` or the overview. */
  function route() {
    var match = /^#(finding|excluded)(?:-(\d+))?$/.exec(location.hash);
    if (!match) { openOverview('none'); return; }
    var item = items.find(function (candidate) { return candidate.dataset.idx === match[2] && candidate.dataset.kind === match[1]; });
    kind = match[1];
    if (item && !matches(item, search.value.trim().toLowerCase())) { clearFilters(); }
    openList(kind, item, 'none');
  }

  all('.tabs button').forEach(function (tab) {
    tab.addEventListener('click', function () {
      if (tab.dataset.page === 'overview') { openOverview('push'); } else { openList(tab.dataset.page, null, 'push'); }
    });
  });

  // A row of the overview opens the list with the matching filter.
  all('tr[data-go]').forEach(function (row) {
    row.addEventListener('click', function () {
      clearFilters();
      ruleFilter.value = row.dataset.rule || '';
      reasonFilter.value = row.dataset.reason || '';
      fileOnly = row.dataset.file || '';
      lastOfKind[row.dataset.go] = null;
      openList(row.dataset.go, null, 'push');
    });
  });

  // ----------------------------------------------------------------- events

  [ruleFilter, severityFilter, reasonFilter, groupBy].forEach(function (control) { control.addEventListener('change', refresh); });
  search.addEventListener('input', refresh);
  [$('clearBtn'), $('noneClear')].forEach(function (button) {
    button.addEventListener('click', function () { clearFilters(); refresh(); });
  });
  $('expandBtn').addEventListener('click', function () {
    var open = anyClosed();
    groups.forEach(function (group) { setOpen(group, open); });
    labelExpand();
  });
  items.forEach(function (item) {
    item.addEventListener('click', function () { explorer.classList.add('reading'); select(item, 'push'); });
  });
  $('prevBtn').addEventListener('click', function () { step(-1); });
  $('nextBtn').addEventListener('click', function () { step(1); });
  $('backBtn').addEventListener('click', function () { explorer.classList.remove('reading'); });

  document.querySelector('.reader').addEventListener('click', function (event) {
    var link = event.target.closest('[data-jump]');
    if (link) {
      jump(link.dataset.jump, +link.dataset.start, +link.dataset.end);
      showPlace(link.title, link.dataset.start);
      return;
    }
    var number = event.target.closest('.line.starts .ln');
    if (!number) { return; }
    var place = number.closest('.file-panel').dataset.file + ':' + number.parentNode.dataset.line;
    var here = (byPlace[place] || []).filter(function (item) { return visible.indexOf(item) !== -1; });
    // Repeated clicks go through the items that start at the same line.
    if (here.length) { select(here[(here.indexOf(current) + 1) % here.length], 'push'); }
  });

  $('copyBtn').addEventListener('click', function () {
    var label = $('copyLabel');
    function done(text) { label.textContent = text; setTimeout(function () { label.textContent = 'Copy location'; }, 1500); }
    if (!navigator.clipboard) { done('Not available'); return; }
    navigator.clipboard.writeText($('where').textContent).then(function () { done('Copied'); }, function () { done('Not available'); });
  });

  document.addEventListener('keydown', function (event) {
    if (event.ctrlKey || event.metaKey || event.altKey || $('help').open) { return; }
    if (event.key === 'Escape' && event.target === search) { search.value = ''; search.blur(); refresh(); return; }
    if (/^(INPUT|SELECT|TEXTAREA)$/.test(event.target.tagName)) { return; }
    var inList = !explorer.hidden;
    // The code keeps the arrow keys when it has the focus, to scroll.
    var inCode = event.target.closest('.code-wrap') !== null;
    var action = {
      '?': function () { $('help').showModal(); },
      '1': function () { openOverview('push'); },
      '2': function () { openList('finding', null, 'push'); },
      '3': function () { openList('excluded', null, 'push'); },
      '/': function () {
        if (!inList) { openList('finding', null, 'push'); }
        explorer.classList.remove('reading');
        search.focus();
        search.select();
      },
      'j': inList && function () { step(1); },
      'k': inList && function () { step(-1); },
      'ArrowDown': inList && !inCode && function () { step(1); },
      'ArrowUp': inList && !inCode && function () { step(-1); },
      ']': inList && function () { stepGroup(1); },
      '[': inList && function () { stepGroup(-1); }
    }[event.key];
    if (action) { event.preventDefault(); action(); }
  });

  window.addEventListener('popstate', route);
  route();
})();
