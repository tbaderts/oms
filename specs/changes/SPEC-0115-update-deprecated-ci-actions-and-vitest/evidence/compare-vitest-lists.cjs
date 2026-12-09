const [b,a]=process.argv.slice(2).map(f=>require(f));
const rel=f=>f.split(String.fromCharCode(92)).join('/').replace(/.*mission-control\//,'');
const fb=new Set(b.map(t=>rel(t.file))),fa=new Map();for(const t of a)fa.set(rel(t.file),t.projectName);
const same=fb.size===fa.size&&[...fb].every(f=>fa.has(f));
const bad=[...fa].filter(([f,p])=>p!==(f.startsWith('test/ui/')?'ui':'node'));
console.log('files before',fb.size,'after',fa.size,'same set',same,'entries',b.length,a.length);
console.log('by project',JSON.stringify(Object.fromEntries([...fa])));console.log('project mismatches',bad);
process.exit(same&&!bad.length?0:1);
