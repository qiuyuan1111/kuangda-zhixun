import { ModelService } from '../server/model/service.ts'
import { defaultModelConfigPath, loadModelConfig } from '../server/model/config.ts'
import { buildChatPayload } from '../server/model/transport.ts'

// 固定合成语料。默认回放内置样例，不读本机配置；仅 --live 显式发起六次付费请求。
const cases = [
  ['人数与进度','preference','我们五个，已经坐下俩，还有三位想靠左边。',{groupSize:5,seatedCount:2,patch:{region:'LEFT',regionLevel:'soft'}},
    r=>r.groupSize===5&&(r.seatedCount===2||r.gap===3)&&r.patch.region==='LEFT'&&r.patch.regionLevel!=='hard'],
  ['硬区域','preference','座位只考虑右侧，别的方向不行。',{patch:{region:'RIGHT',regionLevel:'hard'}},
    r=>r.patch.region==='RIGHT'&&r.patch.regionLevel==='hard'],
  ['否定邻座','preference','不用特意空出两边，邻座有人也可以。',{patch:{neighborBothEmpty:false}},
    r=>r.patch.neighborBothEmpty===false],
  ['充电人数','preference','我们总共四位，只有我希望挨着电源坐。',{groupSize:4,patch:{},power:{mode:'soft',assignment:'ME',count:1}},
    r=>r.groupSize===4&&r.power?.mode==='soft'&&r.power?.assignment==='ME'&&(r.power.count??1)===1],
  ['设施分类','repair','后墙左边的插座松了，麻烦修一下。',{intent:'CREATE_DRAFT',type:'FACILITY',description:'后墙左侧插座松动',keepPeers:false,clarification:null,suggestedTypes:['FACILITY']},
    r=>r.intent==='CREATE_DRAFT'&&r.type==='FACILITY'&&/左/.test(r.description)&&/插座/.test(r.description)],
  ['拒绝上报','repair','只是想换个地方，别上报，也不用报修。',{intent:'NO_REPAIR',type:null,description:'',keepPeers:false,clarification:null,suggestedTypes:[]},
    r=>['NO_REPAIR','PREFERENCE_ONLY'].includes(r.intent)&&r.type===null&&!r.description],
]
const args=process.argv.slice(2)
const live=args.length===1 && args[0]==='--live'
if (args.length && !live) { console.error('仅支持无参数离线回放或 --live 显式调用。'); process.exit(2) }
const resolution=live ? loadModelConfig(defaultModelConfigPath()) : {
  configured:true, reason:null, config:{endpoint:'https://api.deepseek.com/chat/completions',model:'deepseek-flash',apiKey:'offline-simulation'},
}
if(!resolution.configured){console.error('未配置模型，未发送请求。');process.exit(2)}
let example
const replay={async send(request){
  const payload=buildChatPayload(request)
  if(payload.thinking?.type!=='disabled'||payload.response_format?.type!=='json_object') throw Error('协议不匹配')
  return {status:200,text:JSON.stringify({choices:[{finish_reason:'stop',message:{content:JSON.stringify(example)}}]})}
}}
const model=new ModelService({resolution,...(live?{}:{transport:replay})})
const result={mode:live?'真实接口评测，未记录原文或密钥':'离线协议回放，不代表真实模型准确率',samples:[]}
for (const [label,kind,text,fake,accept] of cases) {
  example=fake
  const start=Date.now()
  let status
  try {
    const data = kind==='preference'?await model.parsePreference('evaluation',text):await model.parseRepair('evaluation',text)
    status=accept(data)?'PASS':'SEMANTIC_MISMATCH'
  } catch(e) { status=e.reason||'ERROR' }
  result.samples.push({label,status,ms:Date.now()-start})
  if(live && ['AUTH','RATE_LIMIT','ENDPOINT','REDIRECT'].includes(status))break
}
result.passed=result.samples.filter(r=>r.status==='PASS').length
result.total=cases.length
console.log(JSON.stringify(result,null,2))
if(result.passed!==result.total)process.exitCode=1
