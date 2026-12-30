if (['http://localhost:5173', 'http://127.0.0.1:5173'].includes(location.origin)) {
  document.addEventListener('trackmaster-context-request', event => {
    if (typeof event.detail !== 'string') return;
    let request;
    try { request = JSON.parse(event.detail); } catch { return; }
    if (typeof request?.id !== 'string' || !['status', 'analyze', 'group', 'sort', 'organize', 'advice-tabs'].includes(request.command)) return;
    function respond(result) {
      document.dispatchEvent(new CustomEvent('trackmaster-context-response', {
        detail: JSON.stringify({ ...result, id: request.id }),
      }));
    }
    // Browser writes require explicit confirmation in the extension's content script.
    const confirmations = {
      group: 'TrackMaster: ¿agrupar las pestañas sin grupo por tema?',
      sort: 'TrackMaster: ¿ordenar alfabéticamente los enlaces de cada carpeta de marcadores?',
      organize: 'TrackMaster: ¿agrupar pestañas y ordenar marcadores? TrackMaster consultará Gemini con el resumen de Brave, títulos y direcciones de hasta ocho pestañas recientes y el informe disponible.',
    };
    if (confirmations[request.command] && !window.confirm(confirmations[request.command])) {
      respond({ error: 'Operación cancelada.' });
      return;
    }
    chrome.runtime.sendMessage({ command: request.command }).then(respond).catch(() => {
      respond({ error: 'Recarga TrackMaster tras activar la extensión.' });
    });
  });
}
