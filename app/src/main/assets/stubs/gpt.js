(function(){var n=function(){},self=function(){return this},nul=function(){return null},arr=function(){return[]},str=function(){return''};
function obj(o,names,f){names.split(' ').forEach(function(k){o[k]=f});return o}
var P=obj(obj(obj({},'addEventListener removeEventListener',self),'enableAsyncRendering enableSyncRendering enableLazyLoad enableSingleRequest collapseEmptyDivs disableInitialLoad refresh clear display setCentering updateCorrelator setVideoContent isInitialLoadDisabled',n),'clearCategoryExclusions clearTargeting setCategoryExclusion setCookieOptions setForceSafeFrame setLocation setPrivacySettings setPublisherProvidedId setRequestNonPersonalizedAds setSafeFrameConfig setTagForChildDirectedTreatment setTargeting setTagForUnderAgeOfConsent set',self);
P.getSlots=arr;P.getTargeting=arr;P.getTargetingKeys=arr;P.getAttributeKeys=arr;P.get=nul;
function Slot(id){this.id=id}Slot.prototype=obj({},'addService clearCategoryExclusions clearTargeting defineSizeMapping set setCategoryExclusion setClickUrl setCollapseEmptyDiv setConfig setForceSafeFrame setSafeFrameConfig setTargeting updateTargetingFromMap',self);
Object.assign(Slot.prototype,{get:nul,getAdUnitPath:str,getAttributeKeys:arr,getCategoryExclusions:arr,getDomId:function(){return this.id||''},getResponseInformation:nul,getSlotElementId:function(){return this.id||''},getSlotId:self,getTargeting:arr,getTargetingKeys:arr});
var g=window.googletag=window.googletag||{},q=g.cmd||[];if(g.apiReady)return;
g.apiReady=g.pubadsReady=true;g.cmd={push:function(){for(var i=0;i<arguments.length;i++)try{arguments[i]()}catch(e){}return 1}};
g.companionAds=function(){return P};g.content=function(){return P};g.pubads=function(){return P};
g.defineSlot=function(a,b,id){return new Slot(id)};g.defineOutOfPageSlot=function(a,id){return new Slot(id)};g.destroySlots=function(){return true};g.disablePublisherConsole=n;g.display=n;g.enableServices=n;g.getVersion=str;g.setAdIframeTitle=n;g.setConfig=n;
g.sizeMapping=function(){return{addSize:self,build:nul}};g.enums={OutOfPageFormat:{}};q.forEach(function(f){g.cmd.push(f)})})();
