import json, sys, mcp
PROFILE='e341118b-020b-407c-8c61-08e5f470e124'; HOME='f860088a-b260-4976-87e0-356b57c0701a'
r=mcp.call('get',{'entity':'widgets','id':'6b5beee5-9e5f-4354-9354-cb877f24a553'})
back=json.loads(r['result']['content'][0]['text'])['item']
tiles=[ # (x,y,variable,title,max)
 (0,0,'core_average_temperature','CPU Temp',100),
 (1,0,'gpu_core_temperature','GPU Temp',100),
 (2,0,'gpu_hot_spot_temperature','GPU Hotspot',110),
 (3,0,'gpu_memory_junction_temperature','VRAM Temp',110),
 (4,0,'cpu_package_power','CPU Power',120),
 (0,1,'system_cpu_usage_percent','CPU',100),
 (1,1,'gpu_core_load','RTX 4060',100),
 (2,1,'system_ram_used_gb','RAM Usage',16),
 (3,1,'gpu_memory_used_smalldata','VRAM',8188),
 (4,1,'gpu_package_power','GPU Power',140),
 (0,2,'nvidia_geforce_rtx_4060_laptop_gpu_gpu_core_clock','GPU Clock',3000),
 (1,2,'cpu_core_max_load','CPU Max Core',100),
]
ch=[{'op':'create','entity':'folder','ref':'g','data':{'name':'Gaming','profileId':PROFILE,'parentId':HOME}}]
for x,y,v,t,mx in tiles:
    ch.append({'op':'create','entity':'widget','data':{'folderId':'@g','type':'HistoryGraph','positionX':x,'positionY':y,'width':1,'height':1,
      'data':{'valueVariable':v,'title':t,'subtitle':'','showSubtitle':True,'maxValue':mx,'minValue':0,'flows':'[]','border':{'style':'off'},'thresholdsEnabled':False,'backgroundColor':'#000000'}}})
bd=dict(back['data']); bd['flows']=back['data']['flows']
ch.append({'op':'create','entity':'widget','data':{'folderId':'@g','type':'ActionButton','positionX':4,'positionY':2,'width':1,'height':1,'data':bd}})
res=mcp.call('apply_changes',{'changes':ch,'dryRun':sys.argv[1:]==['dry']})
print(json.dumps(res)[:2500])
