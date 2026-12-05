/* My Work contribution calendar, shared by all hosts. Receives only local display data. */
(function(global){
"use strict";
const zero=()=>[0,0,0,0];
const validDate=s=>typeof s==="string"&&/^\d{4}-\d{2}-\d{2}$/.test(s)&&Number.isFinite(Date.parse(s+"T00:00:00Z"))&&new Date(s+"T00:00:00Z").toISOString().slice(0,10)===s;
const plus=(day,n)=>{const d=new Date(day+"T00:00:00Z");d.setUTCDate(d.getUTCDate()+n);return d.toISOString().slice(0,10)};
const monday=day=>plus(day,-((new Date(day+"T00:00:00Z").getUTCDay()+6)%7));
function intensity(n,t){if(n<=0)return 0;const i=t.findIndex(x=>n<=x);return i<0?4:i+1}
function weeksFor(config,days){
 if(validDate(config.start)&&validDate(config.end)&&config.start<=config.end){
  const list=[];
  for(let d=monday(config.start);d<=config.end&&list.length<54;d=plus(d,7))list.push(d);
  return list;
 }
 return [...new Set(days.filter(d=>validDate(d.day)&&d.counts.some(n=>n>0)).map(d=>monday(d.day)))].sort();
}
const css=`
.fc-card .overview-calendar-top{display:flex;align-items:center;justify-content:space-between;gap:8px;min-width:0}
.fc-card .overview-calendar-title{display:flex;align-items:center;gap:7px;min-width:0}
.fc-card .overview-calendar-title h2{font-size:16px;white-space:nowrap;margin:0}
.fc-card .overview-calendar-help{position:relative;flex-shrink:0}
.fc-card .overview-calendar-help summary{display:grid;place-items:center;width:24px;height:24px;color:#9db9ae;cursor:pointer;font-size:15px;list-style:none}
.fc-card .overview-calendar-help summary::-webkit-details-marker{display:none}
.fc-card .overview-calendar-help p{position:absolute;top:23px;left:-68px;z-index:3;width:min(245px,62vw);padding:10px;border:1px solid #507e68;border-radius:10px;background:#213a33;color:#e4f5ec;font-size:11px;line-height:1.45;box-shadow:0 8px 24px #0007}
.fc-card .fc-scroll{overflow-x:auto;overscroll-behavior-x:contain;margin-top:8px;padding:0 4px 4px;scrollbar-width:thin}
.fc-card .fc-months{position:relative;height:17px;color:#9db9ae;font-size:10px}
.fc-card .month{position:absolute;white-space:nowrap}
.fc-card .fc-grid{display:grid;grid-auto-flow:column;grid-template-rows:repeat(7,17px);grid-auto-columns:17px;gap:3px;width:max-content}
.fc-card .fc-grid .cell{position:relative;display:grid;grid-template-columns:repeat(2,1fr);grid-template-rows:repeat(2,1fr);box-sizing:border-box;gap:1px;width:17px;height:17px;border:1px solid #344149;background:#1c282c;padding:1px;border-radius:3px;margin:0;appearance:none;opacity:1}
.fc-card .fc-grid .cell.dim{opacity:.35}
.fc-card .fc-grid .cell.outside{visibility:hidden}
.fc-card .fc-grid .cell.active,.fc-card .fc-grid .cell:focus-visible{outline:2px solid #fff;outline-offset:2px;z-index:1}
.fc-card .cell-quadrant{min-width:0;min-height:0;background:#283338;border-radius:1px}
.fc-card .cell-quadrant.reserved{background:transparent}
.fc-card .cell-quadrant.active{background:var(--region-color);background:color-mix(in srgb,var(--region-color) var(--quadrant-strength),#394449)}
.fc-card .cell-quadrant[data-intensity="1"]{--quadrant-strength:30%}
.fc-card .cell-quadrant[data-intensity="2"]{--quadrant-strength:51%}
.fc-card .cell-quadrant[data-intensity="3"]{--quadrant-strength:76%}
.fc-card .cell-quadrant[data-intensity="4"]{--quadrant-strength:100%}
.fc-card .cell[data-other="true"]::after,.fc-card .cell[data-failed="true"]::before{content:"";position:absolute;width:4px;height:4px;border-radius:50%}
.fc-card .cell[data-other="true"]::after{right:-1px;bottom:-1px;background:#bac6ca}
.fc-card .cell[data-failed="true"]::before{left:-1px;top:-1px;background:#ef7881}
.fc-card .fc-legend{display:flex;align-items:center;justify-content:flex-start;flex-wrap:wrap;gap:3px 7px;margin-top:8px;color:var(--muted,#9db9ae);font-size:11px}
.fc-card .fc-legend .region-key{display:inline-flex;align-items:center;gap:4px;min-height:24px;padding:2px 5px;white-space:nowrap;color:inherit}
.fc-card .fc-legend button{border:1px solid transparent;background:transparent;border-radius:6px;cursor:pointer}
.fc-card .fc-legend button[aria-pressed="true"]{border-color:var(--key-color)}
.fc-card .fc-legend i{display:inline-block;width:9px;height:9px;border-radius:2px;background:var(--key-color)}
.fc-card [hidden]{display:none!important}
`;
function mount(card){
 const doc=card.ownerDocument;
 if(!doc.getElementById("mykit-contribution-style")){
  const style=doc.createElement("style");
  style.id="mykit-contribution-style";style.textContent=css;doc.head.append(style);
 }
 card.classList.add("fc-card");
 const sc=card.querySelector(".fc-scroll"),grid=card.querySelector(".fc-grid"),axis=card.querySelector(".fc-months");
 const cells=new Map();
 let position=0, rendered=false, generation=0;
 function select(day){
  for(const [key,cell] of cells){
   cell.classList.toggle("active",key===day);
   if(!cell.disabled)cell.setAttribute("aria-pressed",String(key===day));
  }
 }
 function render(cfg){
  if(sc.clientWidth>0)position=sc.scrollLeft;
  const days=cfg.days.filter(d=>Array.isArray(d.counts)&&d.counts.length===4);
  const data=new Map(days.map(d=>[d.day,d]));
  const weeks=weeksFor(cfg,days);
  const thresholds=cfg.thresholds||[1,3,5],cat=cfg.categories;
  const newGrid=doc.createDocumentFragment(),newAxis=doc.createDocumentFragment();
  axis.style.width=Math.max(0,weeks.length*20-3)+"px";cells.clear();
  let last="";
  weeks.forEach((first,w)=>{
   const month=first.slice(0,7);
   if(month!==last){
    const label=doc.createElement("span");label.className="month";
    label.textContent=(last&&month.slice(0,4)!==last.slice(0,4)?month.slice(0,4)+"/":"")+Number(first.slice(5,7))+"月";
    label.style.left=w*20+"px";newAxis.append(label);last=month;
   }
   for(let d=0;d<7;d++){
    const day=plus(first,d),entry=data.get(day)||{counts:zero()};
    const visible=cfg.activeCategories||[];
    const counts=visible.length?entry.counts.map((count,i)=>visible.includes(i)?count:0):entry.counts;
    const total=counts.reduce((a,b)=>a+b,0);
    const outside=(cfg.start&&day<cfg.start)||(cfg.end&&day>cfg.end);
    const cell=doc.createElement("button");cell.type="button";cell.className="cell";cell.dataset.day=day;
    if(outside)cell.classList.add("outside");
    if(cfg.today&&day>cfg.today)cell.classList.add("dim");
    if(entry.other)cell.dataset.other="true";
    if(entry.failures)cell.dataset.failed="true";
    cell.disabled=Boolean(outside||!(cfg.allowEmpty||total||entry.other||entry.failures));
    const detail=cat.map((c,i)=>c.reserved?"":c.label+" "+counts[i]+(cfg.unit||"")).filter(Boolean);
    if(entry.other)detail.push("未归类 "+entry.other+(cfg.unit||""));
    if(entry.failures)detail.push("失败尝试 "+entry.failures+"次");
    cell.title=day+" · "+(visible.length?total:(entry.total??total))+(cfg.unit||"")+"（"+detail.join(" / ")+"）";
    cell.setAttribute("aria-label",cell.title);
    cat.forEach((c,i)=>{
     const span=doc.createElement("span"),level=intensity(counts[i],thresholds);
     span.className="cell-quadrant"+(c.reserved?" reserved":level?" active":"");
     span.dataset.intensity=String(level);span.style.setProperty("--region-color",c.color);
     span.setAttribute("aria-hidden","true");cell.append(span);
    });
    if(!cell.disabled)cell.onclick=()=>{select(day);cfg.onDay?.(day)};
    cells.set(day,cell);newGrid.append(cell);
   }
  });
  grid.replaceChildren(newGrid);axis.replaceChildren(newAxis);select(cfg.selected);
  const focus=cfg.focusLatest||!rendered;
  if(weeks.length)rendered=true;
  const token=++generation;
  global.requestAnimationFrame(()=>{
   if(token!==generation||sc.clientWidth<=0)return;
   sc.scrollLeft=focus?Math.max(0,sc.scrollWidth-sc.clientWidth):position;
   position=sc.scrollLeft;
  });
 }
 return {render,select};
}
global.MyKitContribution={mount,weeksFor,intensity,validDate,monday,plus};
})(globalThis);
