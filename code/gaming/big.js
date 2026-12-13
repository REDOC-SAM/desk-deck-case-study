(function(){if(window.__bigGraphs)return 'already';window.__bigGraphs=1;
var st=document.createElement('style');
st.textContent='.big-graph [data-node-id$="valueLayer.valueRow"]{transform:scale(2.1);transform-origin:center 60%}'
+'.big-graph [data-node-id$="labels.title"]{font-size:20px!important}';
document.head.appendChild(st);
function tag(){var t=document.querySelectorAll('.deck-grid-tile-content');
for(var i=0;i<t.length;i++){var e=t[i],g=e.querySelector('[data-node-id$="historyGraph.valueLayer"]');
var big=!!g&&e.offsetWidth>window.innerWidth*0.3;
if(big!==e.classList.contains('big-graph'))e.classList.toggle('big-graph',big);}}
tag();setInterval(tag,1000);return 'ok';})()
