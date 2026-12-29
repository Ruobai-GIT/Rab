package dev.m0browser.browser

import android.os.SystemClock
import dev.m0browser.browser.core.ViewBindingDto
import org.json.JSONObject

class RabPasswordOffer(val binding: ViewBindingDto, val origin: String, val username: String, val password: String) {
    private val created = SystemClock.elapsedRealtime()
    val expired get() = SystemClock.elapsedRealtime() - created > 60_000L
    override fun toString() = "RabPasswordOffer([redacted])"
}

internal object RabPasswordPage {
    const val BRIDGE = "rabCredentialSubmit"
    fun install(origin: String, token: String): String = """
        (function(){
          if(window!==window.top || location.origin!==${JSONObject.quote(origin)})return;
          if(window.__rabCredentialDocument===${JSONObject.quote(token)})return;
          window.__rabCredentialDocument=${JSONObject.quote(token)};
          document.addEventListener('submit',function(e){
            try {
              const form=e.target;
              if(!(form instanceof HTMLFormElement) || form.method.toLowerCase()!=='post' ||
                 new URL(form.action,location.href).origin!==location.origin)return;
              const result=(${captureFunction() })(form);
              if(result && window.${BRIDGE})window.${BRIDGE}.postMessage(JSON.stringify({
                token:${JSONObject.quote(token)},username:result.username,password:result.password}));
            }catch(e){}
          },true);
        })();
    """.trimIndent()

    private fun captureFunction() = """
        function(form){
          const visible=e=>e && !e.disabled && !e.readOnly && e.getClientRects().length>0;
          const fields=Array.from(form.querySelectorAll('input')).filter(visible);
          const pass=fields.find(e=>e.type==='password'&&e.autocomplete==='new-password') ||
            fields.find(e=>e.type==='password');
          if(!pass || !pass.value || pass.value.length>4096)return null;
          const users=fields.filter(e=>e.type==='email'||e.type==='text'||e.autocomplete==='username');
          const user=users.find(e=>e.autocomplete==='username') || users[0];
          if(!user || !user.value || user.value.length>1024)return null;
          return {username:user.value,password:pass.value};
        }
    """.trimIndent()

    fun capture(origin: String) = """
        (function(){
          if(window!==window.top || location.origin!==${JSONObject.quote(origin)})return null;
          const active=document.activeElement;
          const forms=active&&active.form?[active.form]:Array.from(document.forms);
          const entries=forms.map(${captureFunction()}).filter(Boolean);
          return entries.length===1?entries[0]:null;
        })();
    """.trimIndent()

    fun fill(credential: RabCredential, url: String, token: String): String = """
        (function(){
          if(window!==window.top || location.href!==${JSONObject.quote(url)} ||
             location.origin!==${JSONObject.quote(credential.origin)} ||
             window.__rabCredentialDocument!==${JSONObject.quote(token)})return false;
          const forms=Array.from(document.forms).filter(f=>Array.from(f.elements).some(e=>
            e.type==='password'&&!e.disabled&&e.getClientRects().length>0));
          const active=document.activeElement;
          const form=active&&forms.includes(active.form)?active.form:(forms.length===1?forms[0]:null);
          if(!form)return false;
          const fields=Array.from(form.querySelectorAll('input')).filter(e=>!e.disabled&&!e.readOnly&&e.getClientRects().length>0);
          const pass=fields.find(e=>e.type==='password'&&e.autocomplete!=='new-password');
          const users=fields.filter(e=>e.type==='email'||e.type==='text'||e.autocomplete==='username');
          const user=users.find(e=>e.autocomplete==='username')||users[0];
          if(!pass||!user)return false;
          const setter=Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value').set;
          const set=(e,value)=>{setter.call(e,value);e.dispatchEvent(new Event('input',{bubbles:true}));e.dispatchEvent(new Event('change',{bubbles:true}));};
          set(user,${JSONObject.quote(credential.username)});set(pass,${JSONObject.quote(credential.password)});
          return true;
        })();
    """.trimIndent()
}
