/*
 * SoYes · foreground, single-page output. The site continues to own the
 * player, controls, captions, navigation and playback. No media requests,
 * storage, cookies, account data or device capture in this script.
 * Injected into the top-level viewer with a fresh origin-scoped channel.
 */
(function (ticket) {
  'use strict'
  if (window !== window.top) return false
  function receive(event) {
    if (event.data !== ticket || event.ports.length !== 1) return
    window.removeEventListener('message', receive)
    const port = event.ports[0]
    const send = value => {
      if (!closed) port.postMessage(value)
    }
    let closed = false, video = null, state = 'browse', route = '', source = ''
    let delay = 1800, lag = 48, inFlight = 0, lastStamp = 0
    let sound = null, screen = null, permit = false, live = false, pending = false
    let selection = 0, emptySince = 0
    const clamp = ms => Math.min(3000, Math.max(0, Math.round(ms) || 0))
    const status = value => {
      if (state === value) return
      state = value
      send(value)
    }
    function invalid(reason) {
      stop()
      status(reason)
    }

    // Keep independent picture surfaces, never references to the source
    // decoder's own frame pool. Limit both bytes and age. Size the surfaces
    // once per delay band so that audio jitter cannot reallocate them.
    class Display {
      constructor(element) {
        this.element = element
        this.sheet = document.createElement('canvas')
        this.sheet.setAttribute('aria-hidden', 'true')
        this.ctx = this.sheet.getContext('2d', {alpha:false,desynchronized:true})
        this.items = []
        this.pool = []
        this.bytes = 0
        this.next = -Infinity
        this.reported = -Infinity
        this.layout()
        this.resize = new ResizeObserver(() => this.layout())
        this.resize.observe(element)
        if (element.readyState >= 2) this.draw(element)
        this.capture = (now, metadata) => {
          if (this.ended) return
          this.request()
          if (!live || element.readyState < 2 || document.hidden || element.seeking) return
          if (element.mediaKeys) return invalid('protected')
          const position = metadata ? metadata.mediaTime : element.currentTime
          if (this.previous === position || now+6 < this.next) return
          this.previous = position
          this.next = Math.max(now + 22, this.next + 1000 / 30)
          const w = element.videoWidth, h = element.videoHeight
          if (!w || !h) return
          // The callback can arrive after the frame's audio has advanced.
          // Use its media timestamp, including at 0.5x or 2x playback.
          const correction = (position-element.currentTime)*1000 / (element.playbackRate||1)
          const at = now + Math.max(-75, Math.min(18, correction))
          this.snapshot(at,w,h)
        }
        this.request()
      }
      request() {
        this.callback = this.element.requestVideoFrameCallback
          ? this.element.requestVideoFrameCallback(this.capture) : requestAnimationFrame(this.capture)
      }
      layout() {
        const v = this.element, s = this.sheet.style
        if (this.ended || !v.parentNode) return
        if (v.nextSibling !== this.sheet) v.after(this.sheet)
        const style = getComputedStyle(v)
        Object.assign(s, {
          position: 'absolute', top: v.offsetTop+'px', left: v.offsetLeft+'px',
          width: v.offsetWidth+'px', height: v.offsetHeight+'px', margin: '0',
          transform: style.transform, transformOrigin: style.transformOrigin,
          objectFit: style.objectFit, objectPosition: style.objectPosition,
          background: 'black', zIndex: style.zIndex, borderRadius: style.borderRadius,
          pointerEvents: 'none', visibility: style.visibility
        })
      }
      draw(frame, at) {
        const w=frame.videoWidth||frame.width, h=frame.videoHeight||frame.height
        if (!w || !h || this.ended) return
        if (this.sheet.width !== w || this.sheet.height !== h) {
          this.sheet.width = w
          this.sheet.height = h
        }
        this.ctx.drawImage(frame,0,0,w,h)
        if (at !== undefined) {
          const now=performance.now()
          if (now-this.reported>=900) {
            this.reported=now
            send('frame:'+Math.max(0,Math.round(now-at)))
          }
        }
      }
      snapshot(at,w,h) {
        const count = Math.ceil((delay+200)*.03)+4
        const scale = Math.min(1,1280/Math.max(w,h),Math.sqrt(48*1024*1024/(4*w*h*count)))
        const width=Math.max(1,Math.floor(w*scale)), height=Math.max(1,Math.floor(h*scale))
        if (this.items.length >= count || this.items.length>=100) {
          this.recycle(this.items.shift().image)
        }
        const image = this.pool.pop() || document.createElement('canvas')
        if (image.width !== width || image.height !== height) {
          for (const previous of this.pool) previous.width=previous.height=1
          this.pool.length=0
          image.width=width
          image.height=height
        }
        const size=width*height*4
        while (this.items.length && this.bytes+size>48*1024*1024) {
          const obsolete=this.items.shift().image
          this.bytes-=obsolete.width*obsolete.height*4
          obsolete.width=obsolete.height=1
        }
        try {
          image.getContext('2d',{alpha:false}).drawImage(this.element,0,0,width,height)
          this.bytes+=size
          this.items.push({at,image})
          this.drain()
        } catch { invalid('unavailable') }
      }
      recycle(image) {
        this.bytes-=image.width*image.height*4
        this.pool.push(image)
      }
      sent(stamp,wall) {
        const now=performance.now()
        const submitted=now-Math.max(0,Math.min(180,Date.now()-wall))
        const age=submitted-stamp
        if (age<0 || age>310) return
        lag+=.45*(age-lag)
        // Match each captured frame to the instant the corresponding
        // sound actually entered the encoder, including queue variation.
        for (const item of this.items) {
          if (item.at>stamp) break
          if (item.sent===undefined) item.sent=item.at+age
        }
        this.drain()
      }
      due(item) { return (item.sent===undefined?item.at+lag:item.sent)+delay-18 }
      drain() {
        clearTimeout(this.timer)
        if (this.ended) return
        // The requested delay is relative to the MP3 submission clock.
        // Allow one display refresh to paint the selected frame.
        const now=performance.now()
        let latest=null
        while (this.items.length && this.due(this.items[0])<=now+1) {
          if (latest) this.recycle(latest.image)
          latest=this.items.shift()
        }
        if (latest) {
          if (now-this.due(latest)<180) this.draw(latest.image,latest.at)
          this.recycle(latest.image)
        }
        if (this.items.length) this.timer=setTimeout(()=>this.drain(),Math.max(1,this.due(this.items[0])-now))
      }
      reset() {
        clearTimeout(this.timer)
        this.next=-Infinity
        this.previous=undefined
        for (const frame of this.items) this.recycle(frame.image)
        this.items.length=0
      }
      close() {
        this.ended=true
        this.resize.disconnect()
        if (this.element.cancelVideoFrameCallback) this.element.cancelVideoFrameCallback(this.callback)
        else cancelAnimationFrame(this.callback)
        this.reset()
        for (const image of this.pool) image.width=image.height=1
        this.pool.length=0
        this.sheet.remove()
        this.sheet.width=this.sheet.height=1
      }
    }
    const packer = `
      class StereoBlocks extends AudioWorkletProcessor {
        constructor() {
          super()
          this.samples = new Int16Array(2304)
          this.used = 0
        }
        process(inputs) {
          const left = inputs[0][0], right = inputs[0][1] || left
          if (!left) return true
          for (let i=0;i<left.length;i++) {
            this.samples[this.used++] = Math.max(-32768,Math.min(32767,left[i]*32768))
            this.samples[this.used++] = Math.max(-32768,Math.min(32767,right[i]*32768))
            if (this.used===2304) {
              this.port.postMessage({pcm:this.samples,end:currentTime+(i+1)/sampleRate})
              this.used=0
            }
          }
          return true
        }
      }
      registerProcessor('stereo-blocks',StereoBlocks)
    `
    function transmit(pcm, age) {
      if (!live || closed || document.hidden || inFlight >= 6 || age > 160) return
      const block = new Uint8Array(pcm.buffer)
      const tick = performance.now()
      lastStamp = Math.max(lastStamp+1, Math.round((tick-26-Math.max(0,age))*1000))
      inFlight++
      send('A'+lastStamp+':'+btoa(String.fromCharCode.apply(null,block)))
    }
    async function createSound() {
      const ctx = new AudioContext({sampleRate:44100})
      const sources = new WeakMap()
      let node, active
      try {
        if (ctx.sampleRate !== 44100) throw Error('rate')
        if (ctx.audioWorklet) {
          const module = URL.createObjectURL(new Blob([packer],{type:'application/javascript'}))
          try {
            await ctx.audioWorklet.addModule(module)
            node = new AudioWorkletNode(ctx,'stereo-blocks',{
              numberOfInputs:1,numberOfOutputs:1,outputChannelCount:[2],
              channelCountMode:'explicit',channelCount:2
            })
            node.port.onmessage = e => transmit(e.data.pcm,(ctx.currentTime-e.data.end)*1000)
          } catch { node = null }
          finally { URL.revokeObjectURL(module) }
        }
        // Older WebViews and sites with a restrictive module policy.
        if (!node) {
          node = ctx.createScriptProcessor(1024,2,2)
          const pcm = new Int16Array(2304)
          let i = 0
          node.onaudioprocess = event => {
            const a = event.inputBuffer.getChannelData(0), b = event.inputBuffer.getChannelData(1)
            for (let n=0;n<a.length;n++) {
              pcm[i++] = Math.max(-32768,Math.min(32767,a[n]*32768))
              pcm[i++] = Math.max(-32768,Math.min(32767,b[n]*32768))
              if (i===2304) {
                transmit(pcm, (a.length-1-n)*1000/44100)
                i=0
              }
            }
          }
        }
        // Neither processor writes its outputs. Only silence reaches the
        // phone. Keep the graph running while the foreground player is live.
        node.connect(ctx.destination)
        return {
          link(element) {
            if (active) active.disconnect()
            active = sources.get(element)
            if (!active) {
              active=ctx.createMediaElementSource(element)
              sources.set(element,active)
            }
            active.connect(node)
            ctx.resume().catch(()=>{})
          },
          detach() { if (active) active.disconnect(); active=null },
          close() {
            this.detach()
            if (node.port) node.port.close()
            node.disconnect()
            ctx.close().catch(()=>{})
          }
        }
      } catch (err) {
        ctx.close().catch(()=>{})
        throw err
      }
    }

    function stop() {
      permit = false
      live = false
      pending = false
      selection++
      if (video && !video.paused) video.pause()
      if (screen) screen.close()
      screen = null
      if (sound) sound.detach()
      inFlight = 0
    }
    async function prepare() {
      if (!video || pending || live || closed || document.hidden) return
      if (video.mediaKeys) return invalid('protected')
      pending = true
      permit = true
      const token = ++selection
      video.pause()
      try {
        if (!sound) {
          const track = await createSound()
          if (token !== selection || closed) { track.close();return }
          sound = track
        }
        sound.link(video)
        if (screen) screen.close()
        screen = new Display(video)
        send('prepared')
      } catch { invalid('unavailable') }
    }
    function start() {
      if (!permission() || !pending || !sound || !screen) return
      pending = false
      live = true
      video.muted = false
      video.play().catch(() => { if (live) status('paused') })
      status(video.paused?'paused':'playing')
    }
    function permission() { return permit && video && !document.hidden && !closed }
    function watchRoute() {
      if (location.pathname==='/watch') return new URL(location.href).searchParams.get('v')||''
      if (/^\/(shorts|live)\//.test(location.pathname)) return location.pathname
      return ''
    }
    function refresh() {
      if (closed || document.hidden) return
      const id = watchRoute()
      let target=null, size=0
      if (id) {
        for (const v of document.querySelectorAll('video')) {
          const area=v.offsetWidth*v.offsetHeight
          if (area>size) { target=v; size=area }
        }
      }
      if (!target) {
        if (video && id && !emptySince) emptySince=performance.now()
        if (video && id && performance.now()-emptySince<1400) return
        if (video || route) {
          stop()
          video=null
          route=''
          source=''
          status('browse')
        }
        return
      }
      emptySince=0
      if (video!==target || route!==id) {
        stop()
        video=target
        route=id
        source=''
        if (!video.paused) video.pause()
        status('selected')
      }
      if (video.mediaKeys) {
        if (state!=='protected') invalid('protected')
        return
      }
      if (screen) {
        if (source!==video.currentSrc) {
          screen.reset()
          send('seek')
        }
        screen.layout()
      }
      source=video.currentSrc
      if (!live) {
        if (!video.paused) video.pause()
        return
      }
      if (video.paused || video.ended) status('paused')
      else if (video.muted || !video.volume) status('muted')
      else if (video.readyState<3) status('buffering')
      else status('playing')
    }
    function mediaEvent(event) {
      if (closed || !(event.target instanceof HTMLVideoElement)) return
      if (event.type==='encrypted' && event.target===video) return invalid('protected')
      if (event.target===video && event.type==='seeking') {
        if (screen) screen.reset()
        send('seek')
      }
      if (event.type==='play' && !live && watchRoute()) event.target.pause()
      refresh()
    }
    const events=['play','playing','pause','loadedmetadata','volumechange','seeking','encrypted','ended']
    for (const name of events) document.addEventListener(name,mediaEvent,true)
    const timer=setInterval(refresh,280)
    function close() {
      if (closed) return
      closed=true
      stop()
      clearInterval(timer)
      for (const name of events) document.removeEventListener(name,mediaEvent,true)
      if (sound) sound.close()
      port.close()
    }
    window.addEventListener('pagehide',close,{once:true})
    port.onmessage=e=>{
      const value=e.data
      if (typeof value!=='string') return
      if (value==='prepare') prepare()
      else if (value==='start') start()
      else if (value==='stop') { stop(); status(video?'selected':'browse') }
      else if (value==='pause' && video) video.pause()
      else if (value==='toggle' && live && video) {
        if (video.muted) { video.muted=false;video.volume=1 }
        if (video.paused) video.play().catch(()=>{})
        else if (state!=='muted') video.pause()
      }
      else if (value==='close') close()
      else if (value==='ok') inFlight=Math.max(0,inFlight-1)
      else if (value.startsWith('delay:')) {
        delay=clamp(Number(value.slice(6)))
        if (screen) screen.drain()
      } else if (value.startsWith('sent:')) {
        const [stamp,wall]=value.slice(5).split(':').map(Number)
        if (screen) screen.sent(stamp/1000,wall)
      }
    }
    send('hello')
    refresh()
  }
  window.addEventListener('message',receive)
  return true
})
