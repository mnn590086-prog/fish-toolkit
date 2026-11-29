import { execFile } from 'node:child_process';
import { existsSync } from 'node:fs';

export const name = 'local-fish-dock';

const H = '/root/.dsh/dsh_wechat';
const BOOT = `${H}/bootstrap.sh`;
const GUARD = `${H}/napcat_guard.sh`;
const SMOKE = `${H}/smoke.sh`;

const TARGETS = [
  ['素材桥', 'http://127.0.0.1:8099/health'],
  ['NapCat', 'http://127.0.0.1:3000/'],
  ['面板', 'http://127.0.0.1:6185/'],
];

function run(cmd, timeout = 20000) {
  return new Promise((resolve) => {
    execFile('bash', ['-lc', cmd], { timeout, maxBuffer: 1 << 20 },
      (err, stdout, stderr) => resolve({
        ok: !err,
        out: `${stdout || ''}${stderr || ''}`.trim(),
      }));
  });
}

async function httpCode(url) {
  const r = await run(`curl -s -m 3 -o /dev/null -w '%{http_code}' '${url}'`, 6000);
  return r.out.trim();
}

// 401/403 也算活：NapCat 与面板都要鉴权
function alive(code) {
  return /^(2|3|4)\d\d$/.test(code);
}

async function status() {
  const rows = [];
  let down = 0;
  for (const [label, url] of TARGETS) {
    const code = await httpCode(url);
    const ok = alive(code);
    if (!ok) down += 1;
    rows.push([label, ok ? `在（${code}）` : '没起']);
  }
  const g = await run('pgrep -f "napcat_gua[r]d" | wc -l', 5000);
  const guard = Number((g.out || '0').trim()) > 0;
  if (!guard) down += 1;
  rows.push(['守护', guard ? '在跑' : '没在跑']);
  const q = await run('pgrep -f "/opt/QQ/qq" | wc -l', 5000);
  const qq = Number((q.out || '0').trim()) > 0;
  rows.push(['QQ 进程', qq ? '在' : '不在']);
  return { rows, down, guard, qq };
}

async function startAll() {
  if (!existsSync(BOOT)) return { ok: false, msg: 'bootstrap.sh 不见了' };
  const r = await run(`bash ${BOOT}`, 180000);
  const s = await status();
  return { ok: s.down === 0, msg: s.down === 0 ? '全套都在了' : `还差 ${s.down} 项`, out: r.out.slice(-300) };
}

async function ensureGuard() {
  const g = await run('pgrep -f "napcat_gua[r]d" | wc -l', 5000);
  if (Number((g.out || '0').trim()) > 0) return false;
  if (!existsSync(GUARD)) return false;
  await run(`cd ${H} && setsid nohup bash ${GUARD} >/dev/null 2>&1 &`, 10000);
  return true;
}

// 引擎起来后自检一次；之后每 3 分钟兜一次，DSH 空闲杀进程也能被拉回来
let timer = null;
async function heartbeat() {
  try {
    await ensureGuard();
    const s = await status();
    if (s.down > 0 && existsSync(BOOT)) {
      // 只拉起全栈，不单独硬重启，避免把正在登录的 QQ 打断
      await run(`bash ${BOOT}`, 180000);
    }
  } catch (_) { /* 心跳失败不抛，下一轮再来 */ }
}

export function apply(ctx) {
  setTimeout(() => { heartbeat(); }, 8000);
  timer = setInterval(() => { heartbeat(); }, 3 * 60 * 1000);
  if (typeof timer.unref === 'function') timer.unref();

  ctx.inject(['dshGo'], (ctx) => {
    ctx.dshGo.on('dock-start', async () => {
      const r = await startAll();
      return { toast: r.msg };
    });

    ctx.dshGo.on('dock-check', async () => {
      const s = await status();
      return { open: 'panel:dock', toast: s.down === 0 ? '都在' : `差 ${s.down} 项` };
    });

    ctx.dshGo.strip('dock-strip', (scope, emit, caps) => {
      let stopped = false;
      const tick = async () => {
        if (stopped) return;
        const s = await status();
        const text = s.down === 0
          ? (caps.locale.startsWith('en') ? 'all up' : '全在')
          : (caps.locale.startsWith('en') ? `${s.down} down` : `差 ${s.down} 项`);
        emit({ text, tone: s.down === 0 ? 'good' : 'warn' });
      };
      tick();
      const t = setInterval(tick, 60_000);
      return () => { stopped = true; clearInterval(t); };
    });

    ctx.dshGo.panel('dock', {
      view: () => ({
        type: 'stack',
        title: '小鱼总控',
        children: [
          { type: 'keyValue', items: [
            ['素材桥', { $: 'data.bridge' }],
            ['NapCat', { $: 'data.napcat' }],
            ['面板', { $: 'data.panel' }],
            ['守护', { $: 'data.guard' }],
            ['QQ', { $: 'data.qq' }],
          ] },
          { type: 'actions', items: [
            { label: '启动全部', action: 'start', style: 'primary' },
            { label: '重启守护', action: 'guard' },
            { label: '跑冒烟', action: 'smoke' },
          ] },
          { type: 'text', text: { $: 'data.hint' }, tone: 'muted' },
        ],
      }),
      data: (scope, emit) => {
        let stopped = false;
        const push = async () => {
          if (stopped) return;
          const s = await status();
          const map = Object.fromEntries(s.rows);
          emit({
            bridge: map['素材桥'], napcat: map['NapCat'], panel: map['面板'],
            guard: map['守护'], qq: map['QQ 进程'],
            hint: s.down === 0 ? '全在。QQ 掉线就点启动全部。' : '有服务没起，点「启动全部」。',
          });
        };
        push();
        const t = setInterval(push, 15_000);
        return () => { stopped = true; clearInterval(t); };
      },
      actions: {
        start: async () => {
          const r = await startAll();
          return { toast: r.msg, refresh: true };
        },
        guard: async () => {
          await run(`pkill -f "napcat_gua[r]d"`, 8000);
          const started = await ensureGuard();
          return { toast: started ? '守护已重启' : '守护没能起来', refresh: true };
        },
        smoke: async () => {
          const r = await run(`bash ${SMOKE}`, 120000);
          const tail = r.out.split('\n').filter(Boolean).slice(-2).join(' / ').slice(0, 38);
          return { toast: tail || '冒烟没输出' };
        },
      },
    });
  });
}
