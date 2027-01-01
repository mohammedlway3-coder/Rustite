(function(){
const base='https://github.com/mohammedlway3-coder/Rustite';
const releaseUrl=base+'/releases/latest';
async function loadRelease(){
 const versionNodes=document.querySelectorAll('[data-release-version]');
 const statusNodes=document.querySelectorAll('[data-release-status]');
 const links=document.querySelectorAll('[data-release-link]');
 try{
  const r=await fetch('https://raw.githubusercontent.com/mohammedlway3-coder/Rustite/updates/latest.json',{cache:'no-store'});
  if(!r.ok)throw new Error('metadata unavailable');
  const data=await r.json();
  versionNodes.forEach(n=>n.textContent=data.versionName||'Latest');
  links.forEach(n=>n.href=releaseUrl);
  statusNodes.forEach(n=>n.textContent='Release metadata loaded. Choose your device architecture to see its build.');
  document.querySelectorAll('[data-abi-select]').forEach(select=>{
   const button=document.querySelector(select.getAttribute('data-target'));
   const status=document.querySelector(select.getAttribute('data-status'));
   function update(){
    const item=data.apks&&data.apks[select.value];
    if(item&&item.apkUrl){button.href=item.apkUrl;status.textContent=(data.versionName||'Latest')+' · '+select.value+' · '+(item.sizeBytes?((item.sizeBytes/1048576).toFixed(1)+' MB'):'APK download');}
    else{button.href=releaseUrl;status.textContent='Direct build details unavailable. Open all release assets instead.';}
   }
   select.addEventListener('change',update);update();
  });
 }catch(e){
  versionNodes.forEach(n=>n.textContent='See latest release');
  links.forEach(n=>n.href=releaseUrl);
  statusNodes.forEach(n=>n.textContent='Live release metadata could not be loaded. The release page remains available.');
 }
}
document.querySelectorAll('[data-year]').forEach(n=>n.textContent=new Date().getFullYear());
loadRelease();
})();
/* Small navigation helpers: reading progress and a keyboard-accessible return-to-top control. */
(function(){
 const reduced=window.matchMedia&&window.matchMedia('(prefers-reduced-motion: reduce)').matches;
 const bar=document.createElement('div');
 bar.setAttribute('aria-hidden','true');
 Object.assign(bar.style,{position:'fixed',top:'0',left:'0',height:'3px',width:'0%',zIndex:'100',background:'linear-gradient(90deg,#fa5262,#ff9aa2)',boxShadow:'0 0 12px #fa526288',pointerEvents:'none'});
 document.body.appendChild(bar);
 const top=document.createElement('button');
 top.type='button';top.textContent='↑ Top';top.setAttribute('aria-label','Back to top');
 Object.assign(top.style,{position:'fixed',right:'18px',bottom:'18px',zIndex:'40',padding:'10px 15px',border:'1px solid #526078',borderRadius:'999px',background:'#111b2bea',color:'#fff',font:'700 13px system-ui',cursor:'pointer',opacity:'0',transform:'translateY(8px)',pointerEvents:'none',transition:reduced?'none':'opacity .2s,transform .2s'});
 top.addEventListener('click',()=>window.scrollTo({top:0,behavior:reduced?'auto':'smooth'}));
 document.body.appendChild(top);
 let queued=false;
 function update(){
  const max=document.documentElement.scrollHeight-window.innerHeight;
  const ratio=max>0?Math.min(1,Math.max(0,window.scrollY/max)):0;
  bar.style.width=(ratio*100)+'%';
  const show=window.scrollY>480;
  top.style.opacity=show?'1':'0';top.style.transform=show?'translateY(0)':'translateY(8px)';
  top.style.pointerEvents=show?'auto':'none';
  queued=false;
 }
 window.addEventListener('scroll',()=>{if(!queued){queued=true;window.requestAnimationFrame(update)}},{passive:true});
 window.addEventListener('resize',update,{passive:true});
 update();
})();
