import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { JSDOM } from 'jsdom';
const read = p => readFile(new URL(p, import.meta.url), 'utf8');
const asset = name => read(`../../../app/src/main/assets/compat/${name}`);

test('real EJS supports async JavaScript, worldbook includes and variable writes', async () => {
  const dom=new JSDOM('<body/>',{runScripts:'dangerously'}), w=dom.window;
  try {
    w.eval(await asset('globals.js')); w.eval(await asset('template.js'));
    const result=await w.__tellevTemplate({template:'<% const xs=[1,2,3].map(x=>x*2); setvar("n", xs.reduce((a,b)=>a+b,0)); %><%= await include("nested") %>',
      local:{},global:{},worldCatalog:[{comment:'nested',content:'<%= getvar("n") %><b>原样输出</b>'}]});
    assert.equal(result.content,'12<b>原样输出</b>');
    assert.equal(result.message.n,12);
    const wi=await w.__tellevTemplate({template:'<%= await getwi(null,"section") %>',
      currentWorldBookId:'book',worldCatalog:[{bookId:'book',id:'1',comment:'section',content:'<%= 6*7 %>'}]});
    assert.equal(wi.content,'42');
    await assert.rejects(()=>w.__tellevTemplate({template:'<% await include("missing") %>'}),/Unknown worldbook/);
  } finally { w.close(); }
});
