'use strict';
const $ = id => document.getElementById(id);
const esc = value => String(value ?? '').replace(/[&<>"']/g, x => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[x]));
const image = (path, size='w780') => /^\/[\w.-]+$/.test(path || '') ? `https://image.tmdb.org/t/p/${size}${path}` : '';
const state = {config:{}, tab:'home', page:1, query:'', items:[], hero:null, job:null, poll:null, hls:null, admin:'', seeds:localStorage.getItem('zexxplay-seeds') || '', busy:false};
const previews = [
 {id:1300968,title:'The Hunger Games: Sunrise on the Reaping',media_type:'movie',release_date:'2026',vote_average:7.6,backdrop_path:'/3JCU7NkZeljHmEVgGGhfWouuewP.jpg',poster_path:'/l1QkmF1vuYk65Y3pCNe8K5gJ0Wk.jpg',overview:'Return to the world of Panem, twenty-four years before Katniss Everdeen volunteers. Discover titles with TMDB, then hunt for public HLS sources separately.'},
 {id:5920,name:'The Mentalist',media_type:'tv',first_air_date:'2008',vote_average:8.4,backdrop_path:'/aG0jws8AJpmsRiyUQadCdWziyMw.jpg',poster_path:'/aG0jws8AJpmsRiyUQadCdWziyMw.jpg'},
 {id:2190,name:'South Park',media_type:'tv',first_air_date:'1997',vote_average:8.3,backdrop_path:'/wMbyBgyzhn2eAAt8z9SUcRZVKTJ.jpg',poster_path:'/wMbyBgyzhn2eAAt8z9SUcRZVKTJ.jpg'},
 {id:1421,name:'Modern Family',media_type:'tv',first_air_date:'2009',vote_average:7.9,backdrop_path:'/bDiiWu1QmsHt95tcIULtzarzZfT.jpg',poster_path:'/bDiiWu1QmsHt95tcIULtzarzZfT.jpg'},
 {id:1399,name:'Game of Thrones',media_type:'tv',first_air_date:'2011',vote_average:8.5,backdrop_path:'/hRb50fOGcXic3NO6kUnL9hRXwsg.jpg',poster_path:'/hRb50fOGcXic3NO6kUnL9hRXwsg.jpg'},
 {id:1418,name:'The Big Bang Theory',media_type:'tv',first_air_date:'2007',vote_average:7.9,backdrop_path:'/4o1plAPue8wntFYO8lGZ4qQxQhY.jpg',poster_path:'/4o1plAPue8wntFYO8lGZ4qQxQhY.jpg'},
 {id:124364,name:'FROM',media_type:'tv',first_air_date:'2022',vote_average:8.5,backdrop_path:'/tS8PQabvc5jVTOYPyOQgOiotIK0.jpg',poster_path:'/tS8PQabvc5jVTOYPyOQgOiotIK0.jpg'},
 {id:259909,name:'Dexter: Resurrection',media_type:'tv',first_air_date:'2025',vote_average:8.5,backdrop_path:'/9KIliGHB1FcIS39Ucmn1rLLID9C.jpg',poster_path:'/9KIliGHB1FcIS39Ucmn1rLLID9C.jpg'},
 {id:66732,name:'Stranger Things',media_type:'tv',first_air_date:'2016',vote_average:8.5,backdrop_path:'/89T83vE1ol8wcI879LutCqv7hMa.jpg',poster_path:'/89T83vE1ol8wcI879LutCqv7hMa.jpg'},
 {id:95480,name:'Slow Horses',media_type:'tv',first_air_date:'2022',vote_average:8.1,backdrop_path:'/6VWcSPawl9pSCNJC8G3KNeryVCz.jpg',poster_path:'/6VWcSPawl9pSCNJC8G3KNeryVCz.jpg'},
 {id:79744,name:'The Rookie',media_type:'tv',first_air_date:'2018',vote_average:8.5,backdrop_path:'/3DChAVaTEBsW5l2hllwPsXlJlTI.jpg',poster_path:'/3DChAVaTEBsW5l2hllwPsXlJlTI.jpg'},
 {id:1396,name:'Breaking Bad',media_type:'tv',first_air_date:'2008',vote_average:9.0,backdrop_path:'/hwIAR9FDsKULo8efoOUuxsFtO2u.jpg',poster_path:'/hwIAR9FDsKULo8efoOUuxsFtO2u.jpg'}
];
function title(item){return item.title || item.name || 'Untitled';}
function year(item){return (item.release_date || item.first_air_date || '').slice(0,4);}
function isTV(item){return item.media_type === 'tv' || !!item.first_air_date;}
function toast(text){$('toast').textContent=text;$('toast').hidden=false;clearTimeout(toast.timer);toast.timer=setTimeout(()=>$('toast').hidden=true,6500);}
function open(id){const d=$(id);if(!d.open)d.showModal();}
function close(id){$(id).close();}
async function api(path, opts={}){
 const response=await fetch(path,{...opts,headers:{'Content-Type':'application/json',...(state.admin?{'X-Admin-Token':state.admin}:{}),...opts.headers}});
 let data;try{data=await response.json();}catch{throw Error('Server returned an unreadable response');}
 if(!response.ok)throw Error(typeof data.detail==='string'?data.detail:JSON.stringify(data.detail || 'Request failed'));
 return data;
}
function card(item,index,landscape=false){
 const art=image(landscape?(item.backdrop_path||item.poster_path):(item.poster_path||item.backdrop_path),landscape?'w780':'w500');
 return `<button class="card ${landscape?'landscape-card':'poster-card'}" data-item="${index}" aria-label="Details for ${esc(title(item))}"><div class="card-art">${art?`<img src="${esc(art)}" alt="${esc(title(item))}" loading="lazy">`:''}${landscape?`<span class="card-number">${String(index+1).padStart(2,'0')}</span>`:`<span class="card-label">${isTV(item)?'SERIES':'MOVIE'}</span>`}</div><h3>${esc(title(item))}</h3><div class="card-meta"><span class="star">★ ${Number(item.vote_average || 0).toFixed(1)}</span><span>·</span><span>${esc(year(item))}</span><span>·</span><span>${isTV(item)?'Show':'Movie'}</span></div></button>`;
}
function paintCatalog(){
 $('topRail').innerHTML=state.items.slice(0,10).map((x,i)=>card(x,i,true)).join('');
 $('catalogGrid').innerHTML=state.items.map((x,i)=>card(x,i)).join('');
 if(!state.items.length)$('catalogGrid').innerHTML='<p class="muted">No titles found. You can still search the web directly in Source hunter.</p>';
 document.querySelectorAll('[data-item]').forEach(el=>el.onclick=()=>detail(state.items[Number(el.dataset.item)]));
 document.querySelectorAll('.card img').forEach(img=>img.onerror=()=>{img.hidden=true;});
}
function paintHero(item){
 state.hero=item;
 $('heroArt').style.backgroundImage=`url("${image(item.backdrop_path || item.poster_path,'original')}")`;
 $('heroTitle').textContent=title(item);
 $('heroMeta').innerHTML=`<span class="rating">★ ${Number(item.vote_average || 0).toFixed(1)}</span><span>${esc(year(item))}</span><span>${isTV(item)?'TV series':'Movie'}</span><span class="outline-tag">TMDB METADATA</span>`;
 $('heroOverview').textContent=item.overview || 'Find your next watch. Search public websites for HLS sources and inspect verification evidence before playing.';
 $('heroNote').textContent=state.config.tmdb_configured?'METADATA IS NOT PROOF OF STREAM AVAILABILITY.':'LAYOUT PREVIEW · CONNECT TMDB FOR A LIVE CATALOG';
}
async function loadCatalog(append=false){
 const requestedTab=state.tab;state.page=append?state.page+1:1;
 const kind=state.query?'search':({home:'trending',movies:'movies',series:'series'}[state.tab]||'trending');
 if(!state.config.tmdb_configured){
  state.items=state.query?previews.filter(x=>title(x).toLowerCase().includes(state.query.toLowerCase())):previews.filter(x=>state.tab==='movies'?!isTV(x):state.tab==='series'?isTV(x):true);
  $('catalogNotice').hidden=false;$('catalogNotice').textContent='Layout preview — these are sample metadata cards, not a live catalog or discovered streams. Set TMDB_ACCESS_TOKEN or TMDB_API_KEY on the server. The Python source hunter works independently.';
  $('catalogBadge').textContent='PREVIEW METADATA';$('loadMore').hidden=true;
 }else{
  try{
   const data=await api(`/api/catalog?kind=${kind}&page=${state.page}&q=${encodeURIComponent(state.query)}`);
   if(requestedTab!==state.tab)return;
   const items=(data.results||[]).filter(x=>x.media_type!=='person');
   state.items=append?state.items.concat(items):items;$('catalogNotice').hidden=true;$('loadMore').hidden=state.page>=Math.min(data.total_pages||1,100);$('catalogBadge').textContent='LIVE TMDB';
  }catch(error){toast(error.message);$('catalogNotice').hidden=false;$('catalogNotice').textContent=error.message;return;}
 }
 $('trendingHeading').textContent=state.query?`Results for “${state.query}”`:state.tab==='movies'?'Popular movies':state.tab==='series'?'Popular TV shows':'Trending now';
 $('topHeading').textContent=state.config.tmdb_configured?'Popular right now':'Featured preview titles';
 paintCatalog();if(state.items[0]&&!append)paintHero(state.items[0]);
}
function detail(item){
 const art=image(item.backdrop_path||item.poster_path,'w1280');
 $('detailContent').innerHTML=`<div class="detail-art"></div><div class="detail-body"><span class="section-kicker">${isTV(item)?'TV SERIES':'MOVIE'} / ${esc(year(item))}</span><h2>${esc(title(item))}</h2><p class="rating">★ ${Number(item.vote_average||0).toFixed(1)} <span class="muted">TMDB metadata · not a stream match</span></p><p class="muted">${esc(item.overview || 'Look for this title on the public web. Any HLS results will be verified independently; their movie/episode identity is not automatically established.')}</p><button class="primary" id="detailHunt">⌁ Hunt public HLS sources</button></div>`;
 $('detailContent').querySelector('.detail-art').style.backgroundImage=`url("${art}")`;
 $('detailHunt').onclick=()=>{close('detailDialog');showHunter(`${title(item)} ${year(item)}`);};open('detailDialog');
}
async function showHunter(query){
 if(query!==undefined)$('huntQuery').value=query;
 if(!$('huntSeeds').value)$('huntSeeds').value=state.seeds;
 open('hunterDialog');await recentHunts();
}
async function recentHunts(){
 try{
  const jobs=await api('/api/hunts');
  $('recentHunts').innerHTML=jobs.slice(0,6).map(j=>`<button class="recent-hunt" data-job="${esc(j.id)}">${esc(j.query || 'URL hunt')} · ${esc(j.status)}</button>`).join('')||'<span class="muted">Your hunts will appear here.</span>';
  document.querySelectorAll('[data-job]').forEach(b=>b.onclick=()=>{state.job=b.dataset.job;startPoll();});
  if(!state.job&&jobs[0]){state.job=jobs[0].id;startPoll();}
 }catch(error){toast(error.message);}
}
function startPoll(){clearInterval(state.poll);refreshHunt();state.poll=setInterval(refreshHunt,2500);}
async function refreshHunt(){
 if(!state.job || state.busy)return;state.busy=true;
 try{
  const {job,results,events}=await api(`/api/hunts/${state.job}`);
  $('huntStatus').textContent=job.status.toUpperCase();$('huntIdentity').textContent=`PASS ${job.cycles} · ${job.query || 'DIRECT URL HUNT'}`;
  $('metricPages').textContent=job.pages;$('metricCandidates').textContent=job.candidates;$('metricVerified').textContent=results.length;$('metricBlocked').textContent=job.blocked;
  $('stripStatus').textContent=['running','waiting','queued'].includes(job.status)?'Python hunter active':`${results.length} HLS sources checked`;
  $('stopHunt').hidden=!['running','waiting','queued'].includes(job.status);
  $('huntResults').innerHTML=results.length?results.map((r,i)=>`<article class="result-card"><div class="result-info"><h3>✓ ${esc(new URL(r.url).hostname)}</h3><p>HLS + media sample checked · ${r.variants.length} variants · ${r.segment_count} segments<br><span class="red-text">Title identity not verified</span> · ${r.live?'Live playlist':'On-demand playlist'}</p></div><button class="copy" data-copy="${i}">Copy URL</button><button class="primary" data-play="${i}">▶ Play</button></article>`).join(''):`<div class="empty-state"><span>⌁</span><h3>${['completed','failed','interrupted','stopped'].includes(job.status)?'No verified streams found.':'Following the trail…'}</h3><p>${job.blocked?'Some requests were blocked. See activity below. Try an authorized source URL.':'Only valid HLS playlists with a reachable media sample appear here.'}</p></div>`;
  document.querySelectorAll('[data-copy]').forEach(b=>b.onclick=async()=>{try{await navigator.clipboard.writeText(results[Number(b.dataset.copy)].url);toast('Source URL copied');}catch{toast('Clipboard unavailable in this browser');}});
  document.querySelectorAll('[data-play]').forEach(b=>b.onclick=()=>play(results[Number(b.dataset.play)]));
  $('huntEvents').innerHTML=events.map(e=>`<div class="event-line"><b>${esc(new Date(e.time*1000).toLocaleTimeString())} · ${esc(e.kind)}</b><br>${esc(e.message)}</div>`).join('')||'No requests yet.';
  if(['completed','failed','stopped','interrupted'].includes(job.status))clearInterval(state.poll);
 }catch(error){toast(error.message);clearInterval(state.poll);}finally{state.busy=false;}
}
async function play(result){
 try{
  const session=await api(`/api/hunts/${state.job}/play`,{method:'POST',body:JSON.stringify({url:result.url})});
  const video=$('video');if(state.hls){state.hls.destroy();state.hls=null;}
  $('playerTitle').textContent=new URL(result.url).hostname;
  $('playerMessage').textContent='Media sample verified. Full playback and title identity have not been verified. Encrypted and byte-range HLS are not supported.';
  open('playerDialog');
  if(window.Hls&&Hls.isSupported()){
   state.hls=new Hls({maxBufferLength:20,maxMaxBufferLength:40});state.hls.loadSource(session.url);state.hls.attachMedia(video);
   state.hls.on(Hls.Events.MANIFEST_PARSED,()=>video.play().catch(()=>{}));
   state.hls.on(Hls.Events.ERROR,(_,data)=>{if(data.fatal)$('playerMessage').textContent=`Playback failed: ${data.details}. The upstream source may have expired or returned unsupported media.`;});
  }else if(video.canPlayType('application/vnd.apple.mpegurl')){video.src=session.url;video.play().catch(()=>{});}else{toast('This browser has no supported HLS engine');}
 }catch(error){toast(error.message);}
}
function stopPlayer(){const video=$('video');video.pause();if(state.hls){state.hls.destroy();state.hls=null;}video.removeAttribute('src');video.load();}
$('playerDialog').addEventListener('close',stopPlayer);$('closePlayer').onclick=()=>close('playerDialog');
document.querySelectorAll('[data-close]').forEach(b=>b.onclick=()=>close(b.dataset.close));
document.querySelectorAll('dialog').forEach(d=>d.addEventListener('click',e=>{if(e.target===d){const r=d.getBoundingClientRect();if(e.clientX<r.left||e.clientX>r.right||e.clientY<r.top||e.clientY>r.bottom)d.close();}}));
document.querySelectorAll('[data-scroll]').forEach(b=>b.onclick=()=>$(b.dataset.rail).scrollBy({left:Number(b.dataset.scroll)*500,behavior:'smooth'}));
document.querySelectorAll('[data-tab]').forEach(b=>b.onclick=()=>{if(b.dataset.tab==='sources')return showHunter();state.tab=b.dataset.tab;state.query='';document.querySelectorAll('.nav').forEach(x=>x.classList.toggle('active',x===b));loadCatalog();});
$('openSearch').onclick=()=>{open('searchDialog');$('searchInput').focus();};
$('searchForm').onsubmit=e=>{e.preventDefault();state.query=$('searchInput').value.trim();close('searchDialog');loadCatalog();};
$('openSettings').onclick=()=>{$('savedSeeds').value=state.seeds;$('adminToken').value=state.admin;open('settingsDialog');};
$('saveSettings').onclick=()=>{state.seeds=$('savedSeeds').value.trim();localStorage.setItem('zexxplay-seeds',state.seeds);state.admin=$('adminToken').value;$('huntSeeds').value=state.seeds;close('settingsDialog');toast('Source settings saved');};
$('heroHunt').onclick=()=>showHunter(state.hero?`${title(state.hero)} ${year(state.hero)}`:'');
$('heroInfo').onclick=()=>state.hero?detail(state.hero):document.querySelector('.source-explainer').scrollIntoView({behavior:'smooth'});
$('stripHunt').onclick=()=>showHunter();
$('sampleSeed').onclick=()=>{$('huntSeeds').value='https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8';$('huntQuery').value='';toast('Public test stream selected. It is not associated with a TMDB title.');};
$('huntForm').onsubmit=async e=>{e.preventDefault();$('startHunt').disabled=true;try{const job=await api('/api/hunts',{method:'POST',body:JSON.stringify({query:$('huntQuery').value.trim(),seeds:$('huntSeeds').value.split('\n').map(s=>s.trim()).filter(Boolean),continuous:$('continuous').checked,render_js:$('renderJs').checked,max_pages:20,max_depth:2})});state.job=job.id;startPoll();recentHunts();}catch(error){toast(error.message);}finally{$('startHunt').disabled=false;}};
$('stopHunt').onclick=async()=>{try{await api(`/api/hunts/${state.job}/stop`,{method:'POST'});await refreshHunt();}catch(error){toast(error.message);}};
$('loadMore').onclick=()=>loadCatalog(true);
async function init(){try{state.config=await api('/api/config');$('renderJs').disabled=!state.config.browser_enabled;$('settingsStatus').innerHTML=`<div class="settings-row"><span>TMDB metadata</span><b>${state.config.tmdb_configured?'Connected':'Server key required'}</b></div><div class="settings-row"><span>Web search</span><b>${state.config.search==='brave'?'Brave API':'Public HTML · may be blocked'}</b></div><div class="settings-row"><span>Public JS renderer</span><b>${state.config.browser_enabled?'Installed / enabled':'Disabled'}</b></div>`;await loadCatalog();}catch(error){toast(error.message);}}
init();
