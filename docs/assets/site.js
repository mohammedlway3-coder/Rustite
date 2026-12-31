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