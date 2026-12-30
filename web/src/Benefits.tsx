import { useState, useEffect } from 'react';
import { doc, onSnapshot } from 'firebase/firestore';
import { database } from './firebase';
import catalog from './beneficios.json';
import './benefits.css';

type Change = {month:string; plus:string[]; minus:string[]};
type Catalog = {date:string; offers:string[][]; reports:Change[]};
export function Benefits({uid, dataset, data: initial = catalog}: {uid:string; dataset?:string; data?:Catalog}) {
  const [data,setData] = useState<Catalog>(initial);
  useEffect(() => {
    if (!dataset || !database) return;
    return onSnapshot(doc(database,'users',uid,'datasets',dataset,'reports','student-benefits'), snap => {
      try {
        const next:Catalog = JSON.parse(snap.data()?.payload);
        const strings=(x:unknown):boolean=>Array.isArray(x) && x.every(v=>typeof v==='string');
        if(typeof next.date==='string' && next.date>=initial.date && Array.isArray(next.offers)
          && next.offers.length && next.offers.every(r=>strings(r) && r.length===4)
          && Array.isArray(next.reports) && next.reports.every(r=>typeof r.month==='string' && strings(r.plus) && strings(r.minus)))
          setData(next);
      } catch { /* Use the bundled catalog until the first publication. */ }
    },()=>setData(initial));
  },[uid,dataset,initial]);
  const key = 'tm-benefits-' + uid;
  const latest = data.reports[0]?.month;
  const [seen,setSeen] = useState(() => { try { return localStorage.getItem(key); } catch { return null; } });
  const [group,setGroup] = useState('');
  const unread = latest && latest !== seen;
  return <details className="edu" onToggle={event => {
    if(event.currentTarget.open && latest) {
      setSeen(latest);
      try { localStorage.setItem(key,latest); } catch { /* private browsing */ }
    }
  }}>
    <summary>Beneficios estudiantiles <small>{unread ? 'Nuevo informe · ' + latest : 'Colombia · ' + data.date}</small></summary>
    {data.reports.map(r => <section key={r.month}>
      <h3>Cambios · {r.month}</h3>
      {r.plus.map(x=><p key={x}><strong>Mejora</strong> · {x}</p>)}
      {r.minus.map(x=><p key={x}><strong>Limitación</strong> · {x}</p>)}
    </section>)}
    <label>Filtrar por acceso <select value={group} onChange={e=>setGroup(e.target.value)}>
      <option value="">Todos ({data.offers.length})</option>
      {[...new Set(data.offers.map(o=>o[0]))].map(x=><option key={x}>{x}</option>)}
    </select></label>
    <div>{data.offers.filter(o=>!group || o[0]===group).map(([type,title,info,url])=>
      <article key={title}><small>{type}</small><h3>{title}</h3><p>{info}</p>
        {url.startsWith('https://') && <a href={url} target="_blank" rel="noopener noreferrer">Consultar fuente ↗</a>}
      </article>)}</div>
  </details>;
}
