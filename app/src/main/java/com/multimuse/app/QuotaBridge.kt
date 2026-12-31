package com.multimuse.app

/**
 * Quota bridge script, injected at document start into each account WebView.
 *
 * Method adapted from MIT-licensed open-source Muse multi-account clients
 * (lucaisgrowing/muse-switcher; nicolas-armando/muse-team Sources/quota.js,
 * itself adapted from muse-switcher; codevibe30-hub/muse-switcher-indo and
 * peraja/muse-multi use the same approach on Android). The reader resolves
 * the page's OWN named subscription reader (fetchSubscriptionAction) from
 * modules the page already loaded and calls it with the account's existing
 * login session; if that is unavailable it reads only labelled quota rows
 * inside the Settings usage dialog.
 *
 * Safety: no credentials, cookies or tokens are read; no unknown endpoint
 * is contacted; chat text is never scanned. Only remaining percent and
 * reset date are posted back to the app (extra/top-up tokens are not
 * collected or shown, per 尹老板's instruction).
 */
object QuotaBridge {
    const val SCRIPT = """
(function(){
  if(window.__mmQuotaBridge) return; window.__mmQuotaBridge = true;
  if(location.origin !== 'https://muse.ai' || window !== window.top) return;
  function txt(v){ return typeof v === 'string' ? v.trim().slice(0,120).replace(/\|/g,' ') : ''; }
  function pct(n){ return (typeof n === 'number' && isFinite(n)) ? Math.min(100, Math.max(0, n)) : null; }
  function remaining(label){
    var m = String(label || '').match(/(\d{1,3}(?:[.,]\d+)?)\s*%/);
    if(!m) return null;
    var n = pct(parseFloat(m[1].replace(',', '.')));
    if(n === null) return null;
    if(/\bused\b/i.test(label)) return 100 - n;
    if(/\b(left|remaining)\b/i.test(label)) return n;
    return null;
  }
  function parseQuota(response){
    var s = (response && (response.subscription || (response.data && response.data.subscription))) || response;
    var u = s && s.usage;
    if(!u || typeof u !== 'object') return null;
    var status = u.quotaStatus || u.quota_status;
    var used = pct(typeof u.percentUsed === 'number' ? u.percentUsed : u.percent_used);
    var label = txt(s.usageRowValueLabel || s.usage_row_value_label);
    var left = u.state === 'UNLIMITED' ? null
      : status === 'DEPLETED' ? 0
      : used === null ? remaining(label) : 100 - used;
    if(left === null && !label) return null;
    var reset = (u.resetsAt !== undefined ? u.resetsAt : u.resets_at);
    var ts = null;
    if(typeof reset === 'string' && !/^\d+$/.test(reset)){ var t = Date.parse(reset); if(!isNaN(t)) ts = t / 1000; }
    else if(reset !== null && reset !== undefined && reset !== ''){ var rn = Number(reset); if(isFinite(rn)) ts = rn > 1e11 ? rn / 1000 : rn; }
    return { left:left, label:label,
             reset:(ts > 1e9 && ts < 1e10) ? ts : null, source:'subscription' };
  }
  function settingsQuota(){
    var dialogs = document.querySelectorAll('dialog[open], [role=dialog], [aria-modal=true]');
    for(var d = 0; d < dialogs.length; d++){
      var lines = (dialogs[d].innerText || '').split(/[\n\t]+/)
        .map(function(x){ return x.trim(); }).filter(Boolean);
      var plan = -1, i;
      for(i = 0; i < lines.length; i++){
        if(plan < 0 && /^(free plan|paid plan|base quota|weekly limit|free weekly limit)$/i.test(lines[i])) plan = i;
      }
      if(plan < 0) continue;
      var left = remaining(lines[plan+1] || '');
      if(left === null) continue;
      var reset = null;
      for(i = plan; i < Math.min(lines.length, plan + 6); i++){
        var m = lines[i].match(/reset\w*\s*(?:on\s*)?([A-Za-z]{3,9}\s+\d{1,2}|\d{1,2}\/\d{1,2})/i);
        if(m){ reset = m[1]; break; }
      }
      return { left:left, label:lines[plan+1] || '', resetLabel:reset, source:'settings' };
    }
    return null;
  }
  var action = null, actionModule = null, preload = null, context = null, attempted = false;
  function observe(chunk){
    if(action || !Array.isArray(chunk)) return;
    for(var i = 0; i < chunk.length; i++){
      var item = chunk[i];
      if(Array.isArray(item)){ observe(item); continue; }
      if(typeof item !== 'function') continue;
      var source = '';
      try{ source = Function.prototype.toString.call(item); }catch(e){ continue; }
      if(!preload && source.indexOf('preloadHatchSettingsData') >= 0){
        var pm = source.match(/\.A\((\d+)\)\.then\(\(\{preloadHatchSettingsData\b/);
        if(pm) preload = Number(pm[1]);
      }
      if(source.indexOf('fetchSubscriptionAction') >= 0){
        var m = source.match(/createServerReference\)?\(\s*["']([a-f0-9]{32,64})["'][^)]{0,140}["']fetchSubscriptionAction["']\s*\)/);
        if(m){ action = m[1]; if(Number.isInteger(chunk[i-1])) actionModule = chunk[i-1]; return; }
      }
    }
  }
  var wrapped = new WeakSet();
  function track(runtime){
    if(!runtime || typeof runtime.push !== 'function' || wrapped.has(runtime)) return runtime;
    wrapped.add(runtime);
    if(Array.isArray(runtime)) runtime.forEach(observe);
    var push = runtime.push;
    runtime.push = function(){
      try{ if(!action) for(var i = 0; i < arguments.length; i++) observe(arguments[i]); }catch(e){}
      return push.apply(this, arguments);
    };
    return runtime;
  }
  try{
    var rt = track(globalThis.TURBOPACK || []);
    Object.defineProperty(globalThis, 'TURBOPACK', { configurable:true, enumerable:true,
      get:function(){ return rt; }, set:function(v){ rt = track(v); } });
  }catch(e){}
  function loginVisible(){
    var inputs = document.querySelectorAll('input[type=email],input[type=tel],input[autocomplete=username],input[autocomplete="one-time-code"],input[name=email]');
    for(var i = 0; i < inputs.length; i++) if(inputs[i].getClientRects().length) return true;
    return false;
  }
  function sleep(ms){ return new Promise(function(r){ setTimeout(r, ms); }); }
  function clickables(){
    return Array.prototype.slice.call(document.querySelectorAll(
      'button,a,[role=button],[role=menuitem],[role=tab],[aria-label]'));
  }
  function labelOf(el){
    return ((el.getAttribute && (el.getAttribute('aria-label') || '')) + ' ' +
            (el.innerText || el.textContent || '')).replace(/\s+/g,' ').trim();
  }
  function clickByLabel(patterns){
    var els = clickables();
    for(var p = 0; p < patterns.length; p++)
      for(var i = 0; i < els.length; i++){
        if(!els[i].getClientRects || !els[i].getClientRects().length) continue;
        if(patterns[p].test(labelOf(els[i]))){ els[i].click(); return true; }
      }
    return false;
  }
  function closeSettings(){
    if(clickByLabel([/^close$/i, /close settings/i])) return;
    try{ document.dispatchEvent(new KeyboardEvent('keydown',
      { key:'Escape', code:'Escape', bubbles:true })); }catch(e){}
  }
  async function openUsageAndRead(){
    if(!clickByLabel([/^settings$/i, /open settings/i, /^profile$/i, /account settings/i]))
      return null;
    await sleep(900);
    clickByLabel([/^usage$/i, /usage/i, /^general$/i]);
    await sleep(900);
    var data = settingsQuota();
    closeSettings();
    await sleep(300);
    return data;
  }
  async function read(allowUi){
    var visible = settingsQuota();
    if(visible) return visible;
    if(loginVisible()) return { error:'login' };
    try{
      var runtime = globalThis.TURBOPACK;
      if(runtime && !Array.isArray(runtime) && (action || preload)){
        if(!context){
          var id = 999999991;
          runtime.push(['__mm_init__', id, function(ctx){ context = ctx; }]);
          runtime.push(['__mm_start__', { otherChunks:[], runtimeModuleIds:[id] }]);
        }
        if(!action && preload && context && context.A && !attempted){
          attempted = true;
          await context.A(preload);
        }
        if(action && actionModule && context && typeof context.i === 'function'){
          var reader = null;
          try{
            var exports = context.i(actionModule);
            var vals = Object.values(exports);
            for(var i = 0; i < vals.length; i++)
              if(typeof vals[i] === 'function' && vals[i].${'$'}${'$'}id === action) reader = vals[i];
          }catch(e){}
          if(reader){
            var data = parseQuota(await reader({ includeAgreement:true }));
            if(data) return data;
          }
        }
        if(action && context && context.c && context.c.values){
          var mods = Array.from(context.c.values());
          for(var j = 0; j < mods.length; j++){
            var api = mods[j] && mods[j].exports;
            if(!api || typeof api.callServer !== 'function') continue;
            var d2 = parseQuota(await api.callServer(action, [{ includeAgreement:true }]));
            if(d2) return d2;
            break;
          }
        }
      }
    }catch(e){}
    var after = settingsQuota();
    if(after) return after;
    if(allowUi){
      var ui = await openUsageAndRead();
      if(ui) return ui;
    }
    return { error:'unavailable' };
  }
  window.__mmQuotaRequest = function(id, allowUi){
    var done = function(obj){
      try{ window.mmQuota.postMessage(
        'mm-quota|' + id + '|' + JSON.stringify(obj || { error:'empty' })); }catch(e){}
    };
    Promise.race([read(!!allowUi),
      sleep(12000).then(function(){ return { error:'timeout' }; })])
      .then(done, function(){ done({ error:'exception' }); });
    return true;
  };
})();
"""
}
