(function () {
  'use strict';
  const state = window.__androidAmpTracklist || (window.__androidAmpTracklist = {tracks: [], seen: new Set()});
  const tracks = state.tracks, seen = state.seen, parsed = new Set();
  const clean = value => String(value || '').replace(/\s+/g, ' ').trim();
  const decode = value => { const node = document.createElement('textarea'); node.innerHTML = String(value || ''); return node.value; };
  function add(title, artist, duration, id) {
    title = clean(decode(title)); artist = clean(decode(artist));
    if (!title || tracks.length >= 10000) return;
    const key = id || artist + '\n' + title;
    if (seen.has(key)) return;
    seen.add(key); tracks.push({title, artist, duration: Number(duration) || 0, source: 'vk:' + key});
  }
  for (const node of document.querySelectorAll('[data-audio]')) {
    try {
      const row = JSON.parse(node.getAttribute('data-audio'));
      if (Array.isArray(row)) add(row[3], row[4], row[5], row[1] + '_' + row[0]);
      else add(row.title, row.artist || row.performer, row.duration, row.owner_id + '_' + row.id);
      parsed.add(node);
    } catch (ignored) {}
  }
  for (const node of document.querySelectorAll('.audio_row, .audio_item, .AudioRow, [data-testid="audio-row"]')) {
    if (parsed.has(node) || Array.from(parsed).some(other => node.contains(other))) continue;
    const text = selectors => { const child = node.querySelector(selectors); return child ? child.textContent : ''; };
    const title = text('.audio_row__title_inner, .audio_row__title, .ai_title, .audio_item__title, .AudioRow__title');
    const artist = text('.audio_row__performers, .audio_row__performer, .ai_artist, .audio_item__artist, .AudioRow__artist');
    const time = clean(text('.audio_row__duration, .ai_dur, .audio_item__duration, .AudioRow__duration'));
    const duration = time.split(':').reduce((sum, n) => sum * 60 + (Number(n) || 0), 0);
    const id = node.getAttribute('data-full-id') || node.getAttribute('data-id') || '';
    add(title, artist, duration, id);
  }
  const nameNode = document.querySelector('.audio_page__title, .audio_playlist__title, .AudioPlaylistSnippet__title, .AudioPlaylistPage__title, h1');
  const meta = document.querySelector('meta[property="og:title"]');
  const name = clean(nameNode ? nameNode.textContent : meta ? meta.content : document.title).replace(/\s*[|·]\s*VK.*$/, '') || 'VK Music playlist';
  return JSON.stringify({name, tracks});
})()
