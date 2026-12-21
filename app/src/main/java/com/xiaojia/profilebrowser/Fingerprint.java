package com.xiaojia.profilebrowser;
// 指纹微扰（默认关，保守）：每环境固定种子，Canvas 导出微噪点。
// 只是 JS 层伪装，强风控可识别，与电脑版同类边界。
public class Fingerprint {
    public static String script(long seed) {
        return "(function(){if(window.__xpb_fp)return;window.__xpb_fp=1;var S=" + seed + ";"
          + "function n(i){var x=(S+i*2654435761)>>>0;x^=x>>13;x=(x*1274126177)>>>0;return ((x>>8)%3)-1;}"
          + "var o=CanvasRenderingContext2D.prototype.getImageData;"
          + "CanvasRenderingContext2D.prototype.getImageData=function(){var d=o.apply(this,arguments);"
          + "try{for(var i=0;i<d.data.length;i+=4){if(d.data[i+3]>0)d.data[i]=Math.max(0,Math.min(255,d.data[i]+n(i)));}}catch(e){}return d;};"
          + "})();";
    }
}
