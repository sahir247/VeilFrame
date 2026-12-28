package com.veilframe.app.html

/** CSS pixels throughout. Query one bounded set of page boundaries, never the document text. */
internal object HtmlPagination {
    const val MARGIN = 18
    const val PREPARE = """
        (() => {
          for (const im of document.images) im.loading = 'eager'
          document.querySelectorAll('video,audio').forEach(v => v.pause())
          const s = document.createElement('style')
          s.textContent = 'html {scroll-behavior:auto!important;overflow:visible!important} ' +
              'body {overflow:visible!important} img,svg,canvas {max-width:100%} ' +
              '* {animation-play-state:paused!important;transition:none!important} ' +
              'pre {white-space:pre-wrap;overflow-wrap:anywhere}'
          document.head.appendChild(s)
          for (const e of document.querySelectorAll('body *')) {
            const pos = getComputedStyle(e).position
            if (pos === 'fixed' || pos === 'sticky') e.style.setProperty('position','static','important')
          }
          window.scrollTo(0,0)
          return true
        })()
    """

    const val METRICS = """
        (() => {
          const root = document.documentElement
          let pending = 0, broken = 0, remote = 0
          for (const im of document.images) {
            if (!im.complete) pending++
            else if (!im.naturalWidth && im.currentSrc) {
              broken++
              try {
                const url = new URL(im.currentSrc)
                if (url.origin !== location.origin && ['http:', 'https:'].includes(url.protocol)) remote++
              } catch (_) {}
            }
          }
          if (document.fonts && document.fonts.status === 'loading') pending++
          return [window.innerWidth,Math.max(root.scrollWidth,window.innerWidth),root.scrollHeight,pending,broken,remote]
        })()
    """

    // Respect explicit breaks. Avoid cutting individual text lines, pictures and table rows
    // when they fit. Oversized elements must still make forward progress.
    fun breaks(height: Int, capacity: Int, limit: Int) = """
        (() => {
          const h=$height, size=$capacity, max=$limit
          const blocks=[], forced=[], maxNodes=15000
          function add(rect) {
            if (rect.height>0 && rect.height<size && blocks.length<30000)
              blocks.push([Math.floor(rect.top),Math.ceil(rect.bottom)])
          }
          const elements=document.querySelectorAll('body *')
          const elemCount=Math.min(elements.length,maxNodes)
          for (let i=0; i<elemCount; i++) {
            const e=elements[i], style=getComputedStyle(e), r=e.getBoundingClientRect()
            if (!r.height) continue
            if (/^(page|always|left|right)$/.test(style.breakBefore)) forced.push(Math.floor(r.top))
            if (/^(page|always|left|right)$/.test(style.breakAfter)) forced.push(Math.ceil(r.bottom))
            if (style.breakInside.startsWith('avoid') || e.matches('tr,img,svg,canvas,figure,pre,h1,h2,h3')) add(r)
          }
          const walker=document.createTreeWalker(document.body,NodeFilter.SHOW_TEXT)
          const range=document.createRange()
          let seenText=0
          while (blocks.length<30000 && seenText<maxNodes && walker.nextNode()) {
            seenText++
            const t=walker.currentNode
            if (t.parentElement.matches('script,style,noscript') || !t.textContent.trim()) continue
            range.selectNodeContents(t)
            for (const r of range.getClientRects()) add(r)
          }
          forced.sort((a,b)=>a-b)
          const pages=[0]
          let y=0
          while (y<h && pages.length<=max) {
            let end=Math.min(h,y+size)
            const split=forced.find(v=>v>y && v<end)
            if (split) end=split
            else if (end<h) {
              let safe=end
              for (const [top,bottom] of blocks)
                if (top<end && bottom>end && top>y) safe=Math.min(safe,top)
              if (safe-y>size*0.18) end=safe
            }
            pages.push(end)
            y=end
          }
          return pages
        })()
    """.trimIndent()

    fun validate(ends: List<Int>, height: Int, capacity: Int, limit: Int) {
        require(ends.size in 2..limit + 1 && ends.first() == 0 && ends.last() == height &&
            ends.zipWithNext().all { (a, b) -> a >= 0 && b > a && b - a <= capacity }
        ) { "Cannot fit the complete document in $limit pages. Choose larger paper or split the document." }
    }
}
