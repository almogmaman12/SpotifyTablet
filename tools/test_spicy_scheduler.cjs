const assert = require('node:assert/strict');
const { execFileSync } = require('node:child_process');
const { readFileSync } = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const root = path.resolve(__dirname, '..');
const rendererPath = 'app/src/main/assets/spicy/spicy.js';
const baseline = 'b643fbaa3bd37f00f255d5b4941407340bf00587';
const original = execFileSync('git', ['show', `${baseline}:${rendererPath}`], {
  cwd: root,
  encoding: 'utf8',
});
const current = readFileSync(path.join(root, rendererPath), 'utf8');

class TestElement extends EventTarget {
  constructor(tag, classes = '') {
    super();
    this.tag = tag;
    this.className = classes;
    this.children = [];
    this.attributes = {};
    this.textContent = '';
    this.style = {};
    Object.defineProperties(this.style, {
      setProperty: { value: (key, value) => { this.style[key] = value; } },
      removeProperty: { value: key => { delete this.style[key]; } },
    });
  }

  set className(value) {
    this.classes = new Set(value.split(' ').filter(Boolean));
    this.classList = {
      add: (...names) => names.forEach(name => this.classes.add(name)),
      contains: name => this.classes.has(name),
      remove: name => this.classes.delete(name),
      toggle: (name, enabled) => enabled ? this.classes.add(name) : this.classes.delete(name),
    };
  }

  set innerHTML(value) {
    assert.equal(value, '');
    this.children = [];
  }

  appendChild(child) {
    child.parentNode = this;
    this.children.push(child);
  }

  setAttribute(key, value) {
    this.attributes[key] = value;
  }

  querySelector(selector) {
    assert.ok(selector.startsWith('.'));
    if (this.classes.has(selector.slice(1))) return this;
    for (const child of this.children) {
      const match = child.querySelector(selector);
      if (match) return match;
    }
    return null;
  }

  get offsetHeight() {
    if (this.classes.has('LineWrap')) {
      return Math.round(this.children[0].offsetHeight + parseFloat(this.style.paddingBottom));
    }
    if (this.classes.has('musical-line')) return this.classes.has('Active') ? 38 : 0;
    if (this.classes.has('bg-line')) return 29;
    return 62 + (this.extraHeight || 0);
  }

  snapshot() {
    return {
      tag: this.tag,
      classes: [...this.classes],
      attributes: { ...this.attributes },
      text: this.textContent,
      style: { ...this.style },
      children: this.children.map(child => child.snapshot()),
    };
  }
}

class TestBrowser {
  constructor(source = current, { timeline = true } = {}) {
    this.now = 200;
    this.timelineTime = this.now;
    this.frames = new Map();
    this.timers = new Map();
    this.nextId = 0;
    this.framesRun = 0;
    this.callbacks = [];
    this.page = new TestElement('div');
    this.scroll = new TestElement('div', 'LyricsContent');
    this.container = new TestElement('div', 'SpicyLyricsScrollContainer');
    this.virtual = new TestElement('div', 'VirtualLyricsContainer');
    this.page.appendChild(this.scroll);
    this.scroll.appendChild(this.container);
    this.container.appendChild(this.virtual);
    this.virtual.offsetTop = 90;
    this.scroll.clientWidth = 500;
    this.scroll.clientHeight = 220;
    this.scroll.scrollTop = 0;
    Object.defineProperty(this.scroll, 'scrollHeight', {
      get: () => 250 + (parseFloat(this.virtual.style.height) || 0),
    });

    this.window = new EventTarget();
    this.window.innerWidth = this.scroll.clientWidth;
    this.window.innerHeight = this.scroll.clientHeight;
    this.window.Android = {
      onSeek: position => this.callbacks.push(['seek', position]),
      onUserScroll: scrolling => this.callbacks.push(['scroll', scrolling]),
    };
    const browser = this;
    const document = {
      getElementById: id => id === 'SpicyLyricsPage' ? this.page : null,
      querySelector: selector => this.page.querySelector(selector),
      createElement: tag => new TestElement(tag),
    };
    if (timeline) document.timeline = { get currentTime() { return browser.timelineTime; } };
    vm.runInNewContext(source, {
      document,
      window: this.window,
      Android: this.window.Android,
      navigator: { userAgent: 'Chrome/130.0' },
      console: { log() {} },
      performance: { now: () => this.now },
      ResizeObserver: class {
        constructor(callback) { browser.observeResize = callback; }
        observe() {}
        disconnect() {}
      },
      requestAnimationFrame: callback => {
        const id = this.nextId++;
        this.frames.set(id, callback);
        return id;
      },
      cancelAnimationFrame: id => this.frames.delete(id),
      setTimeout: (callback, delay) => {
        const id = this.nextId++;
        this.timers.set(id, { callback, due: this.now + delay });
        return id;
      },
      clearTimeout: id => this.timers.delete(id),
    }, { filename: rendererPath });
    this.api = this.window.SpicyLyrics;
  }

  tick(interval = 16) {
    const until = this.now + interval;
    for (const [id, timer] of this.timers) {
      if (timer.due > until) continue;
      this.now = timer.due;
      this.timers.delete(id);
      timer.callback();
    }
    this.now = until;
    this.timelineTime = this.now;
    const callbacks = [...this.frames.values()];
    this.frames.clear();
    for (const callback of callbacks) {
      this.framesRun++;
      callback(this.now);
    }
  }

  tickFrames(count, interval) {
    for (let index = 0; index < count; index++) this.tick(interval);
  }

  resize(width, height) {
    this.window.innerWidth = this.scroll.clientWidth = width;
    this.window.innerHeight = this.scroll.clientHeight = height;
    this.window.dispatchEvent(new Event('resize'));
    this.observeResize();
  }

  tap(element) {
    const click = new Event('click');
    Object.defineProperty(click, 'target', { value: element });
    this.scroll.dispatchEvent(click);
  }

  snapshot() {
    return {
      page: this.page.snapshot(),
      scrollTop: this.scroll.scrollTop,
      debug: { ...this.api._debug() },
      callbacks: [...this.callbacks],
    };
  }
}

const lyrics = [
  {
    start: 3800, end: 5500, text: 'Starlit sky',
    words: [{ t: 'Starlit', s: 3800, e: 5200 }, { t: 'sky', s: 5200, e: 5500 }],
    bg: [{ start: 3975, end: 5300, words: [{ t: 'echo', s: 3975, e: 4380 }] }],
  },
  {
    start: 5150, end: 6500, text: 'שלום', opposite: true,
    words: [{ t: 'שלום', s: 5150, e: 6500 }],
  },
  { start: 10000, end: 11200, text: 'The river' },
  { start: 11201, end: 12400, text: 'Turning' },
  { start: 12500, end: 14200, text: 'Out to sea' },
];

function assertSettled(browser, interval = 16) {
  browser.tickFrames(850, interval);
  assert.equal(browser.frames.size, 0, 'settled pause should stop scheduling frames');
  const count = browser.framesRun;
  browser.tickFrames(12, interval);
  assert.equal(browser.framesRun, count, 'sleep should hold without a wake event');
}

function testWakeEvents() {
  const browser = new TestBrowser();
  assert.equal(browser.frames.size, 0, 'page starts without a frame');
  browser.api.setAnchor(4000, true, 1);
  browser.api.setFontSize(26);
  browser.api.setOffsetMs(70);
  browser.resize(495, 225);
  browser.tickFrames(10);
  assert.equal(browser.framesRun, 0, 'empty pages stay asleep through input events');

  browser.api.setLyrics(JSON.stringify({ lines: lyrics }));
  browser.api.setFontSize(31);
  browser.api.setAnchor(4000, false, 1);
  assert.equal(browser.frames.size, 1, 'queued updates share a frame');
  browser.tick();
  assert.equal(browser.api._debug().scrollIdx, 1);
  assert.equal(browser.scroll.style['--DefaultLyricsSize'], '31px');
  assertSettled(browser);

  browser.api.setAnchor(5350, false, 1);
  assert.equal(browser.frames.size, 1, 'paused seek wakes');
  browser.tick();
  assert.equal(browser.virtual.children[1].querySelector('.word').style['--gradient-position'], '68%');
  assertSettled(browser);

  browser.api.setOffsetMs(4800);
  assert.equal(browser.frames.size, 1, 'offset wakes');
  browser.tick();
  assert.equal(browser.api._debug().scrollIdx, 5);
  assertSettled(browser);
  browser.api.setOffsetMs(4800);
  assert.equal(browser.frames.size, 0, 'identical offset leaves the loop asleep');

  browser.api.setFontSize(0);
  assert.equal(browser.frames.size, 1, 'font change wakes');
  browser.tick();
  assert.equal(browser.scroll.style['--DefaultLyricsSize'], undefined);
  assertSettled(browser);

  const virtualHeight = browser.virtual.style.height;
  browser.virtual.children[1].children[0].extraHeight = 8;
  browser.observeResize();
  assert.equal(browser.frames.size, 1, 'resize observer wakes');
  browser.tick();
  assert.equal(parseFloat(browser.virtual.style.height), parseFloat(virtualHeight) + 8);
  assertSettled(browser);

  const oldScrollTop = browser.scroll.scrollTop;
  browser.resize(620, 240);
  assert.equal(browser.frames.size, 1, 'viewport resize wakes');
  browser.tick();
  assert.equal(browser.page.style.width, '620px');
  assert.notEqual(browser.scroll.scrollTop, oldScrollTop);

  browser.api.setLyrics({ lines: [] });
  assert.equal(browser.frames.size, 0, 'clearing lyrics cancels the queued frame');
  browser.tickFrames(20);
  assert.equal(browser.frames.size, 0);
  assert.equal(browser.virtual.children.length, 0);
}

function testScrollHold() {
  const browser = new TestBrowser();
  browser.api.setLyrics({ lines: lyrics });
  browser.api.setAnchor(11700, false, 1);
  assertSettled(browser, 8);
  const centered = browser.scroll.scrollTop;

  browser.scroll.dispatchEvent(new Event('touchstart'));
  assert.equal(browser.frames.size, 1, 'touch starts the paused loop');
  assert.deepEqual(browser.callbacks, [['scroll', true]]);
  browser.tickFrames(75, 8);
  browser.scroll.dispatchEvent(new Event('touchmove'));
  browser.tickFrames(25, 8);
  browser.scroll.dispatchEvent(new Event('touchend'));
  browser.tickFrames(25, 8);
  browser.scroll.dispatchEvent(new Event('wheel'));
  browser.scroll.scrollTop = centered - 85;
  browser.tickFrames(374, 8);
  assert.equal(browser.frames.size, 0, 'paused render sleeps during the remaining scroll hold');
  assert.equal(browser.timers.size, 1, 'scroll hold has one scheduled wake');
  assert.deepEqual(browser.callbacks, [['scroll', true]], 'last gesture extends the whole hold');
  assert.equal(browser.scroll.scrollTop, centered - 85, 'auto-scroll leaves the user position alone');

  browser.tick(8);
  assert.deepEqual(browser.callbacks, [['scroll', true], ['scroll', false]]);
  assert.equal(browser.timers.size, 0);
  assert.ok(browser.scroll.scrollTop > centered - 85 && browser.scroll.scrollTop < centered);
  assertSettled(browser, 8);
  assert.equal(browser.scroll.scrollTop, centered);

  browser.scroll.dispatchEvent(new Event('wheel'));
  assert.equal(browser.frames.size, 1, 'wheel wakes a settled loop');
  browser.tickFrames(150, 8);
  assert.equal(browser.timers.size, 1);
  browser.api.setRenderingEnabled(false);
  assert.equal(browser.timers.size, 0, 'hiding cancels a pending hold wake');
  browser.tickFrames(400, 8);
  assert.equal(browser.frames.size, 0);
  browser.api.setRenderingEnabled(true);
  browser.tick(8);
  assert.deepEqual(browser.callbacks.slice(-2), [['scroll', true], ['scroll', false]]);
}

function testRenderingGate() {
  const browser = new TestBrowser(current, { timeline: false });
  const other = new TestBrowser();
  for (const instance of [browser, other]) {
    instance.api.setLyrics({ lines: lyrics });
    instance.api.setAnchor(3930, true, 1);
    instance.tick();
    assert.equal(instance.frames.size, 1, 'playing keeps a frame queued');
  }
  browser.api.setRenderingEnabled(false);
  assert.equal(browser.frames.size, 0);
  assert.equal(other.frames.size, 1, 'hiding one renderer leaves another playing');
  const count = browser.framesRun;
  browser.api.setAnchor(10300, false, 1);
  browser.api.setFontSize(31);
  browser.api.setOffsetMs(50);
  browser.resize(520, 230);
  browser.tickFrames(160);
  assert.equal(browser.framesRun, count, 'inputs cannot restart a hidden renderer');

  browser.api.setRenderingEnabled(true);
  browser.api.setRenderingEnabled(true);
  assert.equal(browser.frames.size, 1, 'revealing queues one frame');
  browser.tick();
  assert.equal(browser.api._debug().scrollIdx, 5, 'reveal renders the latest anchor');
  assertSettled(browser);
}

function testFirstPopulatedFrame() {
  const baselineBrowser = new TestBrowser(original);
  const changedBrowser = new TestBrowser();
  for (const browser of [baselineBrowser, changedBrowser]) {
    browser.tickFrames(10, 8);
    assert.equal(browser.virtual.children.length, 0);
    browser.api.setLyrics({ lines: lyrics });
    browser.api.setAnchor(4650, false, 1);
    browser.tick(8);
  }
  assert.equal(changedBrowser.framesRun, 1);
  assert.deepEqual(changedBrowser.snapshot(), baselineBrowser.snapshot(), 'first frame after empty sleep at 120 Hz');
}

function testReplay(type) {
  const baselineBrowser = new TestBrowser(original);
  const changedBrowser = new TestBrowser();
  const browsers = [baselineBrowser, changedBrowser];
  let frameCount = 0;
  let movedScroll = false;
  let lastScrollTop = 0;
  function apply(action) { browsers.forEach(action); }
  function frames(count) {
    for (let index = 0; index < count; index++) {
      apply(browser => browser.tick([16, 17, 8, 11, 19][frameCount % 5]));
      frameCount++;
      assert.deepEqual(changedBrowser.snapshot(), baselineBrowser.snapshot(), `${type} frame ${frameCount}`);
      const top = changedBrowser.scroll.scrollTop;
      if (top !== lastScrollTop && lastScrollTop > 0) movedScroll = true;
      lastScrollTop = top;
    }
  }

  apply(browser => {
    browser.api.setLyrics({ type, lines: lyrics });
    browser.api.setAnchor(3200, true, 1.25);
  });
  frames(64);
  const active = changedBrowser.page.querySelector('.Active');
  assert.ok(active);
  assert.equal(active.style['--BlurAmount'], '0px');
  if (type === 'Syllable') {
    const highlight = active.querySelector('.letter');
    assert.ok(parseFloat(highlight.style['--gradient-position']) > -20);
    assert.notEqual(highlight.style.scale, '0.95');
  } else {
    assert.ok(parseFloat(active.style['--gradient-position']) > 0);
  }

  apply(browser => browser.api.setAnchor(5290, false, 1));
  frames(20);
  apply(browser => browser.tap(browser.virtual.children[0].children[0]));
  assert.deepEqual(changedBrowser.callbacks, [], 'interlude taps are ignored');
  apply(browser => browser.tap(browser.virtual.children[1].children[0]));
  assert.deepEqual(changedBrowser.callbacks, [['seek', 3800]]);
  apply(browser => {
    browser.api.setFontSize(41);
    browser.resize(570, 200);
    browser.api.setOffsetMs(-120);
    browser.api.setAnchor(10550, true, 0.85);
  });
  frames(110);

  apply(browser => browser.api.setAnchor(4100, false, 1));
  frames(650);
  assert.equal(changedBrowser.frames.size, 0, 'paused replay settles before seek');
  apply(browser => browser.api.setAnchor(13670, false, 1));
  frames(96);
  assert.ok(movedScroll, 'replay exercises scroll movement');
  apply(browser => browser.api.setAnchor(14800, true, 1));
  frames(12);
  assert.ok(changedBrowser.scroll.classList.contains('LinesAllSung'));
}

testWakeEvents();
testScrollHold();
testRenderingGate();
testFirstPopulatedFrame();
testReplay('Syllable');
testReplay('Line');
console.log('Spicy scheduler and exact rendered-state parity passed for both lyric types.');
