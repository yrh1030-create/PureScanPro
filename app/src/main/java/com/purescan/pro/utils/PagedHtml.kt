package com.purescan.pro.utils

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** 一节内容：纸张、页边距、正文和页眉页脚。长度单位都是 CSS 像素（1/96 英寸） */
class PageHtml(
    val body: String,
    val css: String,
    val width: Float,
    val height: Float,
    val margins: Margins,
    val headerAt: Float = 0f,
    val footerAt: Float = 0f,
    /** h_default / h_first / h_even / f_default …… -> HTML */
    val edges: Map<String, String> = emptyMap(),
    val titlePage: Boolean = false,
    val evenOdd: Boolean = false,
    val startNo: Int? = null,
    val numFmt: String? = null,
    val usesTotal: Boolean = false,
    val tab: Float = 48f,
    val lostPictures: Int = 0,
) {
    data class Margins(val top: Float, val right: Float, val bottom: Float, val left: Float)

    fun html(): String {
        val sb = StringBuilder(body.length + css.length + 9000)
        sb.append("<!DOCTYPE html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\"><style>")
        sb.append("html,body{margin:0;padding:0;background:#fff;color:#000;-webkit-text-size-adjust:none;text-size-adjust:none;}")
        sb.append("body{width:${width}px;position:relative;}")
        sb.append(".pg{box-sizing:border-box;width:${width}px;padding:0 ${margins.right}px 0 ${margins.left}px;position:relative;z-index:0;}")
        sb.append(".pg:before,.pg:after{content:'';display:table;clear:both;}")
        sb.append(css)
        sb.append("</style></head><body><div class=\"pg\" id=\"doc\">").append(body).append("</div>")
        for ((k, v) in edges) sb.append("<div class=\"pg tpl\" id=\"").append(k).append("\">").append(v).append("</div>")
        sb.append("<div id=\"hf\"></div><script>").append(SCRIPT).append("</script></body></html>")
        return sb.toString()
    }

    /** 传给 [SCRIPT] 里 PS.run 的参数 */
    fun args(startNo: Int, total: Int): String = JSONObject()
        .put("H", height.toDouble()).put("mt", margins.top.toDouble()).put("mb", margins.bottom.toDouble())
        .put("hd", headerAt.toDouble()).put("fd", footerAt.toDouble()).put("tab", tab.toDouble())
        .put("title", titlePage).put("even", evenOdd).put("start", startNo).put("total", total).put("fmt", numFmt ?: "")
        .toString()

    companion object {
        /**
         * 在页面里做的三件事：把制表位撑到该到的位置；找出不能切开的地方（每一行字、图片、矮表格行、标题和下一段）再分页；
         * 给每一页配好页眉页脚。只用老浏览器也认识的写法。
         */
        val SCRIPT = """
(function(){
var PS=window.PS={};
function all(s,r){return Array.prototype.slice.call((r||document).querySelectorAll(s));}
function top0(e){return e.getBoundingClientRect().top+window.pageYOffset;}
function tabs(root,def){
  all('.tab',root).slice(0,4000).forEach(function(t){
    var p=t.parentNode; while(p&&!(p.classList&&p.classList.contains('p')))p=p.parentNode; if(!p)return;
    var l=parseFloat(p.getAttribute('data-l')||'0'), pr=p.getBoundingClientRect(), base=pr.left-l, cs=getComputedStyle(p);
    var edge=p.parentNode.getBoundingClientRect(), pcs=getComputedStyle(p.parentNode);
    var full=edge.right-parseFloat(pcs.paddingRight||0)-base;
    var al=p.style.textAlign; p.style.textAlign='left';
    t.style.width='0px';
    var x=t.getBoundingClientRect().left-base, kind='l', lead='', stop=0;
    var pt=t.getAttribute('data-p');
    var list=(p.getAttribute('data-t')||'').split(',').filter(String).map(function(s){var a=s.split(':');return {x:parseFloat(a[0]),k:a[1],d:a[2]};});
    if(pt){ kind=pt=='right'?'r':pt=='center'?'c':'l'; stop=kind=='r'?full:kind=='c'?full/2:x; }
    else {
      if(l>x+0.5) list.push({x:l,k:'l',d:''});
      list.sort(function(a,b){return a.x-b.x;});
      for(var i=0;i<list.length;i++) if(list[i].x>x+0.5){stop=list[i].x;kind=list[i].k;lead=list[i].d;break;}
      if(!stop) stop=(Math.floor(x/def+0.02)+1)*def;
    }
    var w=stop-x;
    if(kind!='l'){
      var ws=p.style.whiteSpace; p.style.whiteSpace='pre';
      var r=document.createRange(); r.setStartAfter(t);
      var next=null; all('.tab',p).some(function(o){if(t.compareDocumentPosition(o)&4){next=o;return true;}return false;});
      if(next)r.setEndBefore(next);else r.setEndAfter(p.lastChild);
      var c=0,rs=r.getClientRects(),a=1e9,b=-1e9; for(var j=0;j<rs.length;j++){if(rs[j].width>0){a=Math.min(a,rs[j].left);b=Math.max(b,rs[j].right);}} if(b>a)c=b-a;
      p.style.whiteSpace=ws;
      w-=kind=='r'?c:c/2;
      if(kind=='r'&&stop>=full-3)w-=1.5;
    }
    t.style.width=Math.max(kind=='l'?1:3,w)+'px';
    if(lead=='d'){t.style.borderBottom='1.4px dotted #000';}
    if(lead=='u'||t.classList.contains('tu')){t.style.borderBottom='1px solid currentColor';}
    p.style.textAlign=al;
  });
}
// 一段文字的每一行 [上, 下]
function lines(p){
  var r=document.createRange(); r.selectNodeContents(p);
  var rs=r.getClientRects(),o=[],y=window.pageYOffset;
  for(var i=0;i<rs.length;i++){var c=rs[i]; if(c.height<2)continue; o.push([c.top+y+c.height*0.14,c.bottom+y-c.height*0.12]);}
  o.sort(function(a,b){return a[0]-b[0];});
  var m=[]; o.forEach(function(c){var k=m[m.length-1]; if(k&&c[0]<k[1]-1)k[1]=Math.max(k[1],c[1]);else m.push([c[0],c[1]]);});
  return m;
}
PS.pages=function(H){
  var solid=[],soft=[],breaks=[],heads=[],doc=document.getElementById('doc'),off=window.pageYOffset;
  function rect(e){var r=e.getBoundingClientRect();return [r.top+off,r.bottom+off];}
  all('.p',doc).forEach(function(p){
    var ls=lines(p); ls.forEach(function(l){solid.push(l);});
    var c=p.classList;
    if(c.contains('wc')&&ls.length>1){
      if(ls.length<4)soft.push([ls[0][0],ls[ls.length-1][1]]);
      else{soft.push([ls[0][0],ls[1][1]]);soft.push([ls[ls.length-2][0],ls[ls.length-1][1]]);}
    }
    if(c.contains('kl')||c.contains('bd')){var b=rect(p); if(b[1]-b[0]<H*0.5)soft.push(b);}
    if(c.contains('kn')){
      var n=p.nextElementSibling; while(n&&n.classList.contains('sp'))n=n.nextElementSibling;
      if(n&&!n.classList.contains('pb')){
        var e; if(n.tagName=='TABLE'){var tr=n.querySelector('tr');e=tr?rect(tr)[1]:rect(n)[1];}else{var nl=lines(n);e=nl.length?nl[Math.min(nl.length,2)-1][1]:rect(n)[1];}
        soft.push([ls.length?ls[0][0]:rect(p)[0],e]);
      }
    }
  });
  all('img,.crop,.solid,.fl',doc).forEach(function(e){var b=rect(e); if(e.classList.contains('ap'))return; if(b[1]-b[0]>2)(b[1]-b[0]<=H?solid:soft).push(b);});
  all('tr',doc).forEach(function(e){var b=rect(e); if(e.classList.contains('cs')||b[1]-b[0]<H*0.4)soft.push(b);});
  all('table',doc).forEach(function(t){
    var h=all('tr.hd',t).filter(function(r){return r.parentNode.parentNode===t||r.parentNode===t;}); if(!h.length)return;
    var tb=rect(t),hb=rect(h[h.length-1])[1]; if(hb-tb[0]<H*0.4&&hb<tb[1]-2)heads.push([tb[0],hb,tb[1]]);
  });
  all('.pb,.pbi',doc).forEach(function(e){
    var y=rect(e)[0];
    if(e.classList.contains('pbi')){
      var p=e.parentNode; while(!p.classList.contains('p'))p=p.parentNode;
      var ls=lines(p),b=rect(e),mid=(b[0]+b[1])/2; y=rect(p)[1];
      for(var i=0;i<ls.length;i++)if(ls[i][0]>mid){y=ls[i][0]-3;break;}
    }
    breaks.push(y);
  });
  breaks.sort(function(a,b){return a-b;});
  var every=solid.concat(soft); every.sort(function(a,b){return a[0]-b[0];}); solid.sort(function(a,b){return a[0]-b[0];});
  function lift(cut,list,y){
    var again=true; while(again){again=false; for(var i=0;i<list.length;i++){var s=list[i]; if(s[0]>=cut-0.5)break; if(s[1]>cut+0.5){cut=s[0];again=true;break;}} if(cut<=y+1)return -1;} return cut;
  }
  var total=rect(doc)[1],y=rect(doc)[0],bi=0,out=[],fresh=true;
  while(out.length<600){
    var rep=null; for(var i=0;i<heads.length;i++)if(y>heads[i][1]-1&&y<heads[i][2]-2&&!fresh)rep=[heads[i][0],heads[i][1]];
    var lim=y+H-(rep?rep[1]-rep[0]:0);
    if(bi<breaks.length&&breaks[bi]<=lim+2){out.push([y,Math.max(y,breaks[bi]),rep]);y=Math.max(y,breaks[bi]);bi++;fresh=true;if(bi>=breaks.length&&y>=total-2){out.push([y,total,null]);break;}continue;}
    if(total<=lim+3){out.push([y,total,rep]);break;}
    var cut=lift(lim,every,y); if(cut<0||cut<y+H*0.12&&lift(lim,solid,y)>y+H*0.5)cut=lift(lim,solid,y); if(cut<0)cut=lim;
    var pv=y; for(i=0;i<every.length&&every[i][0]<cut-0.6;i++)if(every[i][1]<=cut+0.6)pv=Math.max(pv,every[i][1]);
    cut=Math.max(cut-6,(pv+cut)/2); // 切在两行正中间，不擦到下一行的字头
    out.push([y,cut,rep]); fresh=false;
    var nx=1e9; for(i=0;i<every.length;i++)if(every[i][0]>=cut-0.6){nx=every[i][0];break;}
    // 新一页从下一行内容开始，不把段前的空白带过去
    y=nx<1e9&&nx>cut+9&&!(bi<breaks.length&&breaks[bi]<nx)?nx-4:cut;
    if(y>=total-1)break;
  }
  // 最后只剩空白的一页不要
  while(out.length>1&&!breaks.length){var q=out[out.length-1]; if(every.some(function(s){return s[1]>q[0]+1&&s[0]<q[1]+1;}))break; out.pop();}
  return out;
};
function roman(n){var v=[1000,900,500,400,100,90,50,40,10,9,5,4,1],s=['M','CM','D','CD','C','XC','L','XL','X','IX','V','IV','I'],o='';for(var i=0;i<13;i++)while(n>=v[i]){o+=s[i];n-=v[i];}return o;}
function num(n,f){return f=='upperRoman'?roman(n):f=='lowerRoman'?roman(n).toLowerCase():f=='numberInDash'?'- '+n+' -':f=='upperLetter'?String.fromCharCode(64+n):f=='lowerLetter'?String.fromCharCode(96+n):f=='decimalZero'&&n<10?'0'+n:''+n;}
// 窄格子里的两三个字，手机字体稍宽一点就会折成两行：差得不多时借一点格子边距，仍排一行
function squeeze(){
  all('td .p').forEach(function(p){
    var n=p.textContent.length; if(n<2||n>8||p.querySelector('.tab,br,img')||lines(p).length<2)return;
    var w=p.clientWidth,r=document.createRange(); p.style.whiteSpace='pre'; r.selectNodeContents(p);
    var t=r.getBoundingClientRect().width;
    if(t<=w+8&&t<=w*1.16){p.style.marginLeft='-4px';p.style.marginRight='-4px';}else p.style.whiteSpace='';
  });
}
PS.run=function(a){
  var hf=document.getElementById('hf'); hf.innerHTML='';
  tabs(document,a.tab);
  squeeze();
  function tall(k){var m=0;all('.tpl').forEach(function(e){if(e.id.charAt(0)==k)m=Math.max(m,e.getBoundingClientRect().height);});return m;}
  var hh=tall('h'),fh=tall('f');
  var top=Math.max(a.mt,hh?a.hd+hh:0),bot=Math.max(a.mb,fh?a.fd+fh:0); if(top+bot>a.H*0.7){top=a.mt;bot=a.mb;}
  all('.tpl').forEach(function(e){e.style.display='none';});
  var ps=PS.pages(a.H-top-bot);
  // 按整页定位的浮动图章、文本框：落到所在那一页的指定高度
  all('.ap').forEach(function(e){
    var p=e.offsetParent; if(!p)return; var t=top0(p),pg=ps[0]; ps.forEach(function(q){if(t>=q[0]-2)pg=q;});
    e.style.top=(pg[0]+a.mt-top+parseFloat(e.getAttribute('data-y'))-t)+'px';
  });
  var res=[];
  ps.forEach(function(p,i){
    var no=a.start+i,o={a:p[0],b:p[1],r:p[2]};
    ['h','f'].forEach(function(k){
      var kind=a.title&&i==0?'first':a.even&&no%2==0?'even':'default',t=document.getElementById(k+'_'+kind);
      if(!t)return; var c=t.cloneNode(true); c.removeAttribute('id'); c.className='pg'; c.style.display=''; c.style.margin='40px 0';
      all('.pn',c).forEach(function(e){e.textContent=num(no,a.fmt);}); all('.pt',c).forEach(function(e){e.textContent=a.total||ps.length;});
      hf.appendChild(c); o[k]=c;
    });
    res.push(o);
  });
  res.forEach(function(o){['h','f'].forEach(function(k){if(o[k]){var r=o[k].getBoundingClientRect();o[k]=[r.top+window.pageYOffset,r.height];}});});
  return JSON.stringify({top:top,H:a.H,fd:a.fd,hd:a.hd,all:Math.max(document.documentElement.scrollHeight,document.body.scrollHeight,document.body.offsetHeight),pages:res});
};
})();
"""
    }
}

/** 把 [PageHtml] 放进离屏 WebView 排版、分页，再逐页画成图 */
object PagedHtml {

    /** 每英寸 200 点，和常见扫描仪的文档档位一样 */
    const val DPI = 200f

    private class Strip(val from: Float, val to: Float, val at: Float)

    @Volatile
    private var slowDrawEnabled = false

    suspend fun render(context: Context, docs: List<PageHtml>, baseDir: File, onPage: suspend (Bitmap) -> Unit): Int {
        // “共几页”要先把所有分节排一遍才知道
        var total = 0
        val starts = IntArray(docs.size) { 1 }
        if (docs.size > 1 && docs.any { it.usesTotal }) docs.forEach { d -> total += withPage(context, d, baseDir, 1, 0) { _, plan -> plan.getJSONArray("pages").length() } }
        var count = 0
        var no = 1
        docs.forEachIndexed { i, d ->
            starts[i] = d.startNo ?: no
            val n = withPage(context, d, baseDir, starts[i], total) { web, plan ->
                val pages = plan.getJSONArray("pages")
                for (p in 0 until pages.length()) onPage(draw(web, d, plan, pages.getJSONObject(p), context.resources.displayMetrics.density))
                pages.length()
            }
            no = starts[i] + n
            count += n
        }
        return count
    }

    /** 一页由几条拼成：重复表头、正文、页眉、页脚 */
    private fun strips(plan: JSONObject, page: JSONObject): List<Strip> {
        fun f(o: JSONObject, k: String) = o.optDouble(k, 0.0).toFloat()
        fun pair(k: String): FloatArray? = (page.opt(k) as? JSONArray)?.let { floatArrayOf(it.getDouble(0).toFloat(), it.getDouble(1).toFloat()) }
        val out = ArrayList<Strip>()
        var y = f(plan, "top")
        pair("r")?.let { out += Strip(it[0], it[1], y); y += it[1] - it[0] }
        // 上下各多带一点，表格线正好压在切口上
        out += Strip(f(page, "a") - 1.2f, f(page, "b") + 1.4f, y - 1.2f)
        pair("h")?.let { out += Strip(it[0], it[0] + it[1] + 2f, f(plan, "hd")) }
        pair("f")?.let { out += Strip(it[0], it[0] + it[1] + 2f, f(plan, "H") - f(plan, "fd") - it[1]) }
        return out
    }

    private suspend fun draw(web: WebView, d: PageHtml, plan: JSONObject, page: JSONObject, density: Float): Bitmap {
        val s = DPI / 96f * min(1f, 2400f / max(d.width, d.height) / (DPI / 96f))
        val bmp = Bitmap.createBitmap(max(1, (d.width * s).roundToInt()), max(1, (d.height * s).roundToInt()), Bitmap.Config.ARGB_8888)
        withContext(Dispatchers.Main) {
            val c = Canvas(bmp)
            c.drawColor(Color.WHITE)
            for (st in strips(plan, page)) {
                if (st.to - st.from < 1f) continue
                c.save()
                c.clipRect(0f, st.at * s, d.width * s, (st.at + st.to - st.from) * s)
                c.translate(0f, (st.at - st.from) * s)
                c.scale(s / density, s / density)
                web.draw(c)
                c.restore()
            }
        }
        return bmp
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun <T> withPage(context: Context, d: PageHtml, baseDir: File, startNo: Int, total: Int, use: suspend (WebView, JSONObject) -> T): T {
        val density = context.resources.displayMetrics.density
        val viewW = max(100, (d.width * density).roundToInt())
        val viewH = max(100, (d.height * density).roundToInt())
        fun WebView.size(h: Int) {
            measure(View.MeasureSpec.makeMeasureSpec(viewW, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
            layout(0, 0, viewW, h)
        }
        val web = withContext(Dispatchers.Main) {
            if (!slowDrawEnabled) {
                try { WebView.enableSlowWholeDocumentDraw() } catch (_: Throwable) {}
                slowDrawEnabled = true
            }
            WebView(context.applicationContext).apply {
                setBackgroundColor(Color.WHITE)
                isVerticalScrollBarEnabled = false
                isHorizontalScrollBarEnabled = false
                settings.javaScriptEnabled = true
                settings.allowFileAccess = true
                settings.blockNetworkLoads = true
                settings.textZoom = 100
                settings.minimumFontSize = 1
                settings.minimumLogicalFontSize = 1
                settings.useWideViewPort = false
                settings.loadWithOverviewMode = false
                size(viewH)
            }
        }
        try {
            withTimeout(60_000) {
                withContext(Dispatchers.Main) {
                    suspendCancellableCoroutine<Unit> { cont ->
                        val done = AtomicBoolean(false)
                        web.webViewClient = object : WebViewClient() {
                            override fun onPageFinished(view: WebView?, url: String?) {
                                if (done.compareAndSet(false, true) && cont.isActive) cont.resume(Unit)
                            }
                        }
                        web.loadDataWithBaseURL("file://${baseDir.absolutePath}/", d.html(), "text/html", "UTF-8", null)
                    }
                }
            }
            delay(250)
            val raw = withTimeout(60_000) {
                withContext(Dispatchers.Main) {
                    suspendCancellableCoroutine<String?> { cont ->
                        web.evaluateJavascript("PS.run(${d.args(startNo, total)})") { r -> if (cont.isActive) cont.resume(r) }
                    }
                }
            }
            val text = JSONTokener(raw ?: "null").nextValue() as? String ?: throw IOException("排版失败，手机的系统网页组件（WebView）可能太旧")
            val plan = JSONObject(text)
            withContext(Dispatchers.Main) { web.size(max(viewH, (plan.getDouble("all") * density).roundToInt() + 2)) }
            delay(400)
            return use(web, plan)
        } finally {
            withContext(Dispatchers.Main) {
                web.stopLoading()
                web.destroy()
            }
        }
    }
}
