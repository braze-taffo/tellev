'use strict';
// A self-contained, deterministic landscape. No native package, network or key is needed.
function illustration(prompt) {
  let seed = 17;
  for (let i=0; i<prompt.length; ++i) seed = (Math.imul(seed,31) + prompt.charCodeAt(i)) >>> 0;
  const palettes = [
    [[41,98,129],[254,205,156],[117,145,149],[49,103,109],[27,66,79]],
    [[88,94,148],[252,185,157],[176,125,151],[92,89,139],[45,49,89]],
    [[64,138,132],[252,226,164],[136,165,129],[54,127,111],[21,76,81]]
  ];
  const [top,bottom,far,mid,near] = palettes[seed % palettes.length];
  const phase = (seed % 91) / 13;
  const sunX = 55 + seed%62, sunY = 45 + (seed>>>8)%24;
  const size = 160;
  const pixels = [];
  for (let y=0;y<size;y++) {
    pixels.push(0);
    for (let x=0;x<size;x++) {
      const h = Math.min(1,y/112);
      let rgb = top.map((c,i) => Math.round(c*(1-h)+bottom[i]*h));
      if ((x-sunX)**2 + (y-sunY)**2 < 289) rgb = [255,238,189];
      if (y > 85+13*Math.sin(x/19+phase)+3*Math.cos(x/5)) rgb = far;
      if (y > 101+14*Math.sin(x/29+phase/2)+4*Math.cos(x/11)) rgb = mid;
      if (y > 118) {
        rgb = y%5===0 && Math.abs(x-sunX+Math.sin(y)*9)<13 ? [253,210,154] : far;
        if (y > 145-25*Math.abs(x-80)/80+5*Math.sin(x/26+phase)) rgb = near;
      }
      pixels.push(...rgb);
    }
  }
  return png(size,pixels);
}
function png(size,pixels) {
  const bytes = [137,80,78,71,13,10,26,10];
  function word(n) { return [n>>>24,n>>>16&255,n>>>8&255,n&255]; }
  function chunk(type,data) {
    const raw = Array.from(type, c => c.charCodeAt(0)).concat(data);
    bytes.push(...word(data.length));
    let crc = -1;
    for (const x of raw) {
      bytes.push(x);
      crc ^= x;
      for (let k=0;k<8;k++) crc = (crc>>>1) ^ (crc&1 ? 0xedb88320 : 0);
    }
    bytes.push(...word(~crc));
  }
  chunk('IHDR',[...word(size),...word(size),8,2,0,0,0]);
  let a=1,b=0;
  const z=[120,1];
  for (let offset=0;offset<pixels.length;offset+=32768) {
    const len=Math.min(32768,pixels.length-offset);
    z.push(offset+len===pixels.length ? 1:0,len&255,len>>>8,~len&255,~len>>>8&255);
    for(let i=0;i<len;i++) {
      const v=pixels[offset+i];
      z.push(v); a=(a+v)%65521; b=(b+a)%65521;
    }
  }
  z.push(...word(b*65536+a));
  chunk('IDAT',z);
  chunk('IEND',[]);
  let out='';
  const alphabet='ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/';
  for(let i=0;i<bytes.length;i+=3) {
    const bits=bytes[i]<<16 | bytes[i+1]<<8 | (bytes[i+2]||0);
    out+=alphabet[bits>>>18]+alphabet[bits>>>12&63]+
      (i+1<bytes.length?alphabet[bits>>>6&63]:'=')+
      (i+2<bytes.length?alphabet[bits&63]:'=');
  }
  return out;
}
module.exports = {
  activate(ctx) {
    ctx.provide('image.generate', (request,call) => {
      if (request.mediaType && request.mediaType !== 'image') throw Error('仅支持图片');
      const desc = ctx.resources.create('image/png',illustration(String(request.prompt||'')),
        {base64:true,fileName:'landscape.png'});
      if (!ctx.resources.grant(desc.handle,call.callerPluginId)) throw Error('头像授权失败');
      return {resourceHandle:desc.handle, mediaType:'image', format:'png', mimeType:'image/png'};
    });
  }
};
