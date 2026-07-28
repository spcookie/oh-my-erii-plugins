// ── Shared API module ────────────────────────────────────────────
const ImageHost = (() => {
  const TOKEN = new URLSearchParams(location.search).get('token') || '';
  const API_BASE = '{{CONTEXT_PATH}}api/image-host/';

  // Auto-append token to all same-origin nav links
  document.addEventListener('DOMContentLoaded', () => {
    if (!TOKEN) return;
    document.querySelectorAll('a').forEach(a => {
      const href = a.getAttribute('href');
      if (!href || href.startsWith('#') || href.includes('token=')) return;
      // Match relative paths or same-origin absolute URLs
      const isLocal = !href.includes('://') || href.startsWith(location.origin);
      if (isLocal) {
        a.href = href + (href.includes('?') ? '&' : '?') + 'token=' + TOKEN;
      }
    });
  });

  async function request(path, opts = {}) {
    const url = new URL(path, location.origin);
    if (TOKEN) url.searchParams.set('token', TOKEN);
    const headers = opts.headers || {};
    if (TOKEN && !url.searchParams.has('token')) {
      headers['Authorization'] = 'Bearer ' + TOKEN;
    }
    const res = await fetch(url, { ...opts, headers });
    if (res.status === 401) throw new Error('Unauthorized');
    return res;
  }

    async function httpError(res) {
        let detail = '';
        try {
            const body = await res.text();
            if (body) {
                try {
                    detail = JSON.parse(body).error || body;
                } catch (_) {
                    detail = body;
                }
            }
        } catch (_) {
            // Ignore response parsing errors and retain the HTTP status.
        }
        detail = String(detail).replace(/\s+/g, ' ').trim().slice(0, 200);
        return new Error(`HTTP ${res.status}${detail ? ': ' + detail : ''}`);
    }

  async function list(params = {}) {
    const qs = new URLSearchParams(params);
    const res = await request(API_BASE + 'images?' + qs);
      if (!res.ok) throw await httpError(res);
    return res.json();
  }

  async function upload(file, onProgress) {
    return new Promise((resolve, reject) => {
      const xhr = new XMLHttpRequest();
      const url = new URL(API_BASE + 'images', location.origin);
      if (TOKEN) url.searchParams.set('token', TOKEN);
      url.searchParams.set('filename', file.name);
      url.searchParams.set('contentType', file.type || 'application/octet-stream');
      xhr.open('POST', url);
      xhr.setRequestHeader('Authorization', 'Bearer ' + TOKEN);
      xhr.responseType = 'json';
      xhr.upload.onprogress = (e) => {
        if (onProgress && e.lengthComputable) onProgress(e.loaded, e.total);
      };
      xhr.onload = () => {
        if (xhr.status >= 200 && xhr.status < 300) resolve(xhr.response);
        else reject(new Error(xhr.response?.error || xhr.statusText || ("HTTP " + xhr.status)));
      };
      xhr.onerror = () => reject(new Error('Network error'));
      xhr.send(file);
    });
  }

  async function getMeta(id) {
    const res = await request(API_BASE + 'images/' + id);
    if (!res.ok) throw new Error('Not found');
    return res.json();
  }

  async function del(id) {
    const res = await request(API_BASE + 'images/' + id, { method: 'DELETE' });
    if (!res.ok && res.status !== 204) throw new Error('Delete failed');
  }

  function randomImageUrl() {
    return API_BASE + 'random';
  }

  function downloadUrl(id) {
    const url = new URL(API_BASE + 'images/' + id + '/download', location.origin);
    if (TOKEN) url.searchParams.set('token', TOKEN);
    return url.toString();
  }

  function formatSize(bytes) {
    if (bytes < 1024) return bytes + ' B';
    if (bytes < 1048576) return (bytes / 1024).toFixed(1) + ' KB';
    return (bytes / 1048576).toFixed(1) + ' MB';
  }

  async function copyImageTempUrl(id) {
    try {
      const res = await request(API_BASE + 'images/' + id + '/temp-url');
      if (!res.ok) throw new Error('Failed to get temp URL');
      const data = await res.json();
      await navigator.clipboard.writeText(new URL(data.url, location.origin).toString());
      toast('链接已复制');
    } catch (e) {
      // Fallback
      try {
        const res = await request(API_BASE + 'images/' + id + '/temp-url');
        const data = await res.json();
        const input = document.createElement('input');
        input.value = new URL(data.url, location.origin).toString();
        document.body.appendChild(input);
        input.select();
        document.execCommand('copy');
        document.body.removeChild(input);
        toast('链接已复制');
      } catch (_) { toast('复制失败'); }
    }
  }

  function toast(msg) {
    let el = document.querySelector('.toast');
    if (!el) { el = document.createElement('div'); el.className = 'toast'; document.body.appendChild(el); }
    el.textContent = msg;
    el.classList.add('show');
    clearTimeout(el._t); el._t = setTimeout(() => el.classList.remove('show'), 2500);
  }

  return { TOKEN, request, list, upload, getMeta, del, downloadUrl, randomImageUrl, formatSize, toast, copyImageTempUrl };
})();
