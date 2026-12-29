(function(){var id=Array.from(crypto.getRandomValues(new Uint8Array(16)),function(b){return b.toString(16).padStart(2,'0')}).join('');
var F=function(){};F.prototype.get=function(o,f){f=f||o;setTimeout(function(){f(id,[])},1)};F.get=function(o,f){f=f||o;setTimeout(function(){f([])},1)};F.x64hash128=function(){return id};window.Fingerprint2=F;
window.FingerprintJS={load:function(){return Promise.resolve({get:function(){return Promise.resolve({visitorId:id,components:{}})}})},hashComponents:function(){return id}}})();
