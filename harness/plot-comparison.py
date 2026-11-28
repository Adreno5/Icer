"""Render the sealed Icer measurements and a geometrically faithful open-loop replay."""
import json
import os
import subprocess
from pathlib import Path

HERE = Path(__file__).resolve().parent
os.environ.setdefault("MPLCONFIGDIR", str(HERE / "tmp" / "plot-font-cache"))
import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt
import numpy as np
from matplotlib import font_manager, ticker
from matplotlib.colors import ListedColormap
from matplotlib.lines import Line2D
from matplotlib.patches import Patch

OUT = HERE / "figures"
PAPER, TEXT, MUTED, GRID = "#fcfbf8", "#172f38", "#526970", "#d7e1df"
OLD, NEW, CENTER, ICE = "#a15320", "#00756e", "#374b59", "#dcefeb"
OLD_FILL = "#e5c0a4"
LABELS = {"algorithm_test_map":"综合测试", "boundary_map":"边界", "hairpin_map":"发卡弯",
          "lookahead_map":"前瞻", "oscillation_map":"摆动"}


def setup():
    available = {f.name for f in font_manager.fontManager.ttflist}
    family = next((v for v in ("Microsoft YaHei", "Noto Sans CJK SC", "PingFang SC", "Source Han Sans SC", "SimHei") if v in available), None)
    if not family:
        raise SystemExit("Install a Simplified Chinese font (e.g. Noto Sans CJK SC) to render these figures.")
    plt.rcParams.update({"font.family": family, "font.size": 12, "text.color": TEXT, "axes.labelcolor": MUTED,
                         "xtick.color": MUTED, "ytick.color": MUTED, "figure.facecolor": PAPER,
                         "axes.facecolor": PAPER, "savefig.facecolor": PAPER, "axes.unicode_minus": False,
                         "axes.linewidth": .7, "legend.frameon": False})


def frame(number, title):
    fig = plt.figure(figsize=(11.8, 7.0), dpi=150)
    fig.text(.052,.952,"ICER   /   冰船实测",color=MUTED,fontsize=10.5,weight="bold")
    fig.text(.948,.952,f"{number:02d}  /  02",ha="right",color=MUTED,fontsize=10.5)
    fig.text(.05,.862,title,fontsize=25,weight="bold")
    return fig


def rule(fig, y):
    fig.add_artist(Line2D([.05,.95],[y,y],transform=fig.transFigure,color=GRID,lw=.9))


def save(fig, filename, description):
    OUT.mkdir(exist_ok=True)
    fig.savefig(OUT / filename, dpi=150, metadata={"Title": description, "Software": "Icer replay charts"})
    plt.close(fig)


def paired_bars(fig, rect, rows, field, labels, fmt, ticks, heading, caption):
    ax=fig.add_axes(rect); x,y,w,h=rect
    fig.text(x,y+h+.085,heading,fontsize=16,weight="bold")
    fig.text(x,y+h+.046,caption,fontsize=11.5,color=MUTED)
    positions=np.arange(len(rows))[::-1]
    maximum=max(rec[field] for row in rows for rec in row['values'])
    ax.set_xlim(0,maximum*1.20); ax.set_ylim(-.53,len(rows)-.47)
    for i,(dy,fill,ink) in enumerate(((.172,OLD_FILL,OLD),(-.172,NEW,NEW))):
        vals=[r['values'][i][field] for r in rows]
        ax.barh(positions+dy,vals,height=.232,color=fill,edgecolor=ink,lw=.65,zorder=3)
        for pos,val in zip(positions+dy,vals):
            ax.text(val+maximum*.018,pos,format(val,fmt),va="center",color=ink,fontsize=11,weight="bold" if i else "normal")
    ax.set_xticks(ticks); ax.tick_params(axis="x",length=0,pad=6,labelsize=10)
    ax.set_yticks(positions,[LABELS[r['name']] for r in rows] if labels else [""]*len(rows))
    ax.tick_params(axis="y",length=0,pad=12,labelsize=13,labelcolor=TEXT)
    for spine in ax.spines.values(): spine.set_visible(False)
    ax.grid(axis="x",color=GRID,linewidth=.8); ax.set_axisbelow(True)
    ax.axvline(0,color=MUTED,lw=.85)


def overview(data):
    rows=[r for r in data['rows'] if r['primary']]
    before,after=(data['aggregate'][s] for s in ('baseline','actual'))
    fig=frame(1,"五张主图，完赛更快，也更贴线")
    fig.text(.052,.802,"同一起点、路线和终点。每行是一张图，两项指标都是越短越好。",fontsize=12,color=MUTED)
    fig.legend(handles=[Patch(facecolor=OLD_FILL,edgecolor=OLD,label="优化前"),Patch(facecolor=NEW,edgecolor=NEW,label="优化后")],
               loc="center right",bbox_to_anchor=(.955,.866),ncol=2,handlelength=1.3,columnspacing=1.2,fontsize=12)
    rule(fig,.765)
    dt=before['seconds']-after['seconds']; dr=1-after['rmsCrossTrack']/before['rmsCrossTrack']
    paired_bars(fig,[.143,.245,.357,.387],rows,'seconds',True,'.2f',[0,20,40,60],"完赛用时（模拟秒）",
                f"五图合计  {before['seconds']:.2f} → {after['seconds']:.2f} 秒，省 {dt:.2f} 秒")
    paired_bars(fig,[.574,.245,.374,.387],rows,'rmsCrossTrack',False,'.3f',[0,.5,1,1.5],"横向偏差 RMS（格）",
                f"按 tick 加权  {before['rmsCrossTrack']:.3f} → {after['rmsCrossTrack']:.3f} 格，降 {dr:.1%}")
    rule(fig,.168)
    changes=[r['values'][1]['ticks']-r['values'][0]['ticks'] for r in data['rows']]
    counts=(sum(v<0 for v in changes),changes.count(0),sum(v>0 for v in changes))
    fig.text(.052,.099,f"全部 {len(changes)} 个场景",fontsize=14,weight="bold")
    fig.text(.052,.056,"只按完赛用时分类",fontsize=10.5,color=MUTED)
    strip=fig.add_axes([.284,.063,.664,.065]); strip.set_xlim(0,len(changes)); strip.set_ylim(0,1); strip.axis('off')
    offset=0
    for n,word,col,ink in zip(counts,("更快","持平","更慢"),("#c8e6df","#e3e8e6","#f2d8c5"),(NEW,MUTED,OLD)):
        if n:
            strip.barh(.5,n,left=offset,height=.88,color=col,edgecolor=PAPER,lw=1.8)
            strip.text(offset+n/2,.50,f"{n} 项{word}",va='center',ha='center',fontsize=11.5,color=ink,weight='bold')
        offset+=n
    save(fig,'01-five-tracks.png','Icer: five primary courses and all-case finish-time counts')


def track(data):
    e=data['example']; old,new=next(r['values'] for r in data['rows'] if r['name']==e['name'])
    route=np.asarray(e['route']); traces=[np.asarray(t) for t in e['traces']]
    fig=frame(2,"宽 U 弯：同一条中心线，两条实际航迹")
    fig.text(.052,.801,"左图放大弯道；右图按沿路线走过的距离对齐，比较两艘船在同一位置的偏差。",fontsize=12,color=MUTED)
    styles=[((0,(5,2.2)),OLD,'^'),('-',NEW,'o')]
    linekeys=[Line2D([],[],color=CENTER,ls=(0,(1,2)),lw=2,label='目标中心线')]
    for (style,col,_),label in zip(styles,['优化前','优化后']): linekeys.append(Line2D([],[],color=col,ls=style,lw=2.6,label=label))
    fig.legend(handles=linekeys,ncol=3,bbox_to_anchor=(.95,.747),loc='center right',handlelength=1.8,columnspacing=1.3,fontsize=11)
    rule(fig,.708)
    fig.text(.061,.644,"弯道俯视",fontsize=16,weight='bold'); fig.text(.546,.644,"全程横偏绝对值（格）",fontsize=16,weight='bold')
    ax=fig.add_axes([.073,.202,.397,.404]); xmin,xmax,zmin,zmax=e['extent']
    ax.imshow(e['ice'],origin='lower',extent=e['extent'],cmap=ListedColormap(['#f3f1eb',ICE]),vmin=0,vmax=1,interpolation='nearest',aspect='equal')
    for t,(ls,col,mk) in zip(traces,styles):
        ax.plot(t[:,0],t[:,1],ls=ls,color=col,lw=2.25,zorder=3)
        p=t[1:][np.argmax(np.abs(t[1:,3]))]; ax.plot([p[0],p[4]],[p[1],p[5]],color=col,lw=1,zorder=4)
        ax.plot(p[0],p[1],marker=mk,markersize=5,markeredgecolor=col,markerfacecolor=PAPER,zorder=6)
    ax.plot(route[:,0],route[:,1],color=CENTER,ls=(0,(1,2)),lw=1.35,zorder=5)
    ax.set(xlim=(xmin,xmax),ylim=(zmin,zmax),xlabel='世界 X（格）',ylabel='世界 Z（格）')
    ax.xaxis.set_major_locator(ticker.MultipleLocator(10)); ax.yaxis.set_major_locator(ticker.MultipleLocator(10))
    ax.text(.04,.043,'入弯 ↑',transform=ax.transAxes,fontsize=10,weight='bold',bbox=dict(facecolor=PAPER,edgecolor='none',pad=1.7))
    ax.text(.96,.043,'↓ 出弯',transform=ax.transAxes,ha='right',fontsize=10,weight='bold',bbox=dict(facecolor=PAPER,edgecolor='none',pad=1.7))
    for s in ax.spines.values(): s.set_color(GRID)
    ax.tick_params(labelsize=9,length=3,color=GRID)
    cross=fig.add_axes([.546,.235,.398,.355]); s0,s1=e['bend']
    cross.axvspan(s0,s1,facecolor='#eaf1ed',edgecolor='none'); peaks=[]
    for t,(ls,col,mk) in zip(traces,styles):
        x,y=t[:,2],np.abs(t[:,3]); cross.plot(x,y,color=col,ls=ls,lw=2.25,zorder=3)
        i=1+int(np.argmax(y[1:])); peaks.append(y[i]); cross.plot(x[i],y[i],marker=mk,color=col,markerfacecolor=PAPER,markersize=6,zorder=4)
        cross.annotate(f'{y[i]:.2f}',(x[i],y[i]),xytext=(6,8),textcoords='offset points',color=col,fontsize=12,weight='bold')
    cross.set_xlim(0,route[-1,2]); cross.set_ylim(0,max(peaks)*1.27)
    cross.text((s0+s1)/2,.96,'转弯段',transform=cross.get_xaxis_transform(),ha='center',va='top',fontsize=10,color=MUTED)
    cross.set_xlabel('路线弧长（格）'); cross.xaxis.set_major_locator(ticker.MaxNLocator(5,steps=[1,2,2.5,5,10])); cross.yaxis.set_major_locator(ticker.MaxNLocator(5,integer=True)); cross.grid(axis='y',color=GRID,lw=.8); cross.set_axisbelow(True)
    for s in ('top','right','left'): cross.spines[s].set_visible(False)
    cross.spines['bottom'].set_color(GRID); cross.tick_params(length=0,labelsize=10,pad=5)
    rule(fig,.131)
    items=[('完赛用时',f"{old['seconds']:.2f} → {new['seconds']:.2f} 秒"),('全程横偏 RMS',f"{old['rmsCrossTrack']:.2f} → {new['rmsCrossTrack']:.2f} 格"),('船底未全在冰上',f"{old['offIceTicks']} → {new['offIceTicks']} tick")]
    for x,(label,value) in zip([.071,.380,.700],items):
        fig.text(x,.085,label,fontsize=10,color=MUTED); fig.text(x,.036,value,fontsize=16,weight='bold')
    save(fig,'02-wide-u.png','Icer: authenticated trajectory and lateral-distance profile on the wide U bend')


if __name__=='__main__':
    data=json.loads(subprocess.check_output(['node',str(HERE/'chart-data.mjs')],cwd=HERE.parent))
    setup(); overview(data); track(data)
    print(f"{len(data['rows'])} measured courses; both replay hashes verified. Figures: {OUT}")
