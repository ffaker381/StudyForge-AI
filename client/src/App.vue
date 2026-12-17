<script setup lang="ts">
import { nextTick, onMounted, onUnmounted, ref } from 'vue'
import { ArrowRight, Eye, EyeOff, UserRound, LockKeyhole, LibraryBig, CalendarDays, BookOpen, Check, ChevronLeft, ChevronRight, FileText,
  Layers, LogOut, Plus, Trash2, X } from 'lucide-vue-next'
import { api, RequestError, type Draft, type Page, type Project } from './api'
import Books from './Books.vue'
import Materials from './Materials.vue'

const ready = ref(false)
const showPassword=ref(false)
const registering = ref(false)
const username = ref('')
const password = ref('')
const user = ref<string | null>(null)
const busy = ref(false)
const error = ref('')
const dialog = ref<HTMLDialogElement>()
const current = ref<Project>()
const statusNames: Record<string,string> = {
  DRAFT:'草稿', ANALYZING:'解析中', GENERATING:'生成中', VALIDATING:'校验中', EXPORTING:'打包中',
  FAILED:'任务失败', CANCELED:'已取消', WAIT_CONFIRM:'待确认', COMPLETED:'已完成', PARTIAL_SUCCESS:'部分完成'
}
const nextSteps:Record<string,string> = {
  DRAFT:'上传资料', FAILED:'查看原因', CANCELED:'继续任务', WAIT_CONFIRM:'编辑大纲',
  COMPLETED:'查看学习包', PARTIAL_SUCCESS:'查看交付'
}
const working = ref(false)
const deleting = ref(false)
const modalOpen = ref(false)
const blankPage = (): Page => ({ items: [], total: 0, page: 1, size: 9 })
const projects = ref(blankPage())
const blankDraft = (): Draft => ({
  title: '', goal: '', options: { handbook: true, quiz: true, targetWords: 6000, questionCount: 20 }
})
const draft = ref(blankDraft())
const date = new Intl.DateTimeFormat('zh-CN', { dateStyle: 'medium' })

function clearWorkspace() {
  closeDialog()
  draft.value = blankDraft()
  projects.value = blankPage()
  user.value = null
  password.value = ''
  showPassword.value=false
}

async function run(work: () => Promise<void>) {
  if (busy.value) return
  busy.value = true
  error.value = ''
  try {
    await work()
  } catch (e) {
    if (e instanceof RequestError && (e.status === 401 || e.status === 403) && user.value) {
      clearWorkspace()
      await api.session().catch(() => {})
    }
    error.value = e instanceof RequestError ? e.message : '无法连接服务，请检查后重试'
  } finally {
    busy.value = false
  }
}

async function load(page = 1) {
  projects.value = await api.projects(page)
}

function initialize() {
  run(async () => {
    user.value = await api.session()
    ready.value = true
    if (user.value) {
      await load()
      let resume=0
      try{resume=Number(sessionStorage.getItem('sf:editing:'+user.value))}catch{ /* optional */ }
      if(resume && Number.isSafeInteger(resume)) await display(resume)
    }
  })
}

function signIn() {
  run(async () => {
    user.value = await api.signIn(username.value, password.value, registering.value)
    password.value = ''
    showPassword.value=false
    registering.value = false
    await load()
  })
}

function signOut() {
  run(async () => {
    await api.logout()
    clearWorkspace()
    username.value = ''
  })
}

function open(id?:number){ run(()=>display(id)) }

async function display(id?:number){
    try{sessionStorage.removeItem('sf:editing:'+user.value)}catch{ /* optional */ }
    current.value = id ? await api.project(id) : undefined
    draft.value = blankDraft()
    deleting.value = false
    working.value=false
    await nextTick()
    dialog.value?.showModal()
    modalOpen.value = true
    if(dialog.value) dialog.value.scrollTop=0
}

function closeDialog() {
  try{sessionStorage.removeItem('sf:editing:'+user.value)}catch{ /* optional */ }
  const refresh = !!current.value
  dialog.value?.close()
  modalOpen.value = false
  current.value = undefined
  error.value = ''
  if (refresh && !busy.value) run(() => load(projects.value.page))
}

function save() {
  run(async () => {
    await api.create(draft.value)
    closeDialog()
    await load()
  })
}

function remove() {
  run(async () => {
    await api.remove(current.value!.id)
    try { sessionStorage.removeItem('sf:plan:'+user.value+':'+current.value?.id) } catch { /* optional */ }
    closeDialog()
    const p = projects.value
    await load(p.items.length === 1 && p.page > 1 ? p.page - 1 : p.page)
  })
}

// Refresh the board only while a visible project is running in the background.
const refreshBoard = window.setInterval(async () => {
  const previous = projects.value
  if (!user.value || busy.value || modalOpen.value || document.hidden) return
  if (!previous.items.some(p => ['ANALYZING','GENERATING','VALIDATING','EXPORTING'].includes(p.status))) return
  const updated = await api.projects(previous.page).catch(() => undefined)
  if (updated && previous === projects.value && !busy.value && !modalOpen.value) projects.value = updated
}, 3500)
onUnmounted(() => window.clearInterval(refreshBoard))
onMounted(initialize)
</script>

<template>
  <header class="mast">
    <div class="wrap bar">
      <div class="brand"><img src="/mark.svg" alt="" width="36" height="36" />StudyForge <span>AI</span></div>
      <div v-if="user" class="profile">
        <b>{{ user[0].toUpperCase() }}</b><span>{{ user }}</span>
        <button class="icon" aria-label="退出登录" title="退出登录" :disabled="busy" @click="signOut"><LogOut /></button>
      </div>
    </div>
  </header>
  <main v-if="!ready" class="wrap waiting">
    <p role="status">{{ error || '正在打开工作台…' }}</p>
    <button v-if="error" @click="initialize">重试</button>
  </main>
  <main v-else-if="!user" class="wrap welcome">
    <section class="cover">
      <span class="kicker"><LibraryBig/> 学习工作台</span>
      <h1>把零散资料<br />变成复习手册<span>。</span></h1>
      <p>整理多份资料，生成带出处的笔记和离线练习题。</p>
      <Books class="illustration"/>
    </section>
    <form class="signin" @submit.prevent="signIn">
      <h2>{{ registering ? '创建账号' : '欢迎回来' }}</h2>
      <p>{{ registering ? '创建你的个人学习工作台' : '登录后继续你的学习项目' }}</p>
      <label>用户名<span class="field"><UserRound/>
        <input v-model.trim="username" required pattern="[A-Za-z0-9_]{3,32}" maxlength="32"
          placeholder="3–32 位字母、数字或下划线" autocomplete="username" /></span>
      </label>
      <label for="secret">密码</label><span class="field"><LockKeyhole/>
        <input id="secret" v-model="password" :type="showPassword?'text':'password'" required minlength="8" maxlength="72"
          :autocomplete="registering ? 'new-password' : 'current-password'" placeholder="至少 8 个字符" /><button type="button" class="icon" :aria-label="showPassword?'隐藏输入内容':'显示输入内容'" @click="showPassword=!showPassword"><EyeOff v-if="showPassword"/><Eye v-else/></button></span>
      <p v-if="error" role="alert">{{ error }}</p>
      <button class="primary" :disabled="busy">{{ registering ? '注册并登录' : '登录' }} <ArrowRight /></button>
      <div class="toggle">
        {{ registering ? '已有账号？' : '初次使用？' }}
        <button type="button" class="link" :disabled="busy"
          @click="registering = !registering; showPassword=false; password = ''; error = ''">
          {{ registering ? '返回登录' : '创建账号' }}
        </button>
      </div>
    </form>
  </main>
  <main v-else class="wrap workspace">
    <div class="bar heading">
      <div><span class="kicker"><LibraryBig/> 学习工作台</span><h1>我的项目 <small>{{ projects.total }}</small></h1></div>
      <button class="primary" :disabled="busy" @click="open()"><Plus />新建项目</button>
    </div>
    <p v-if="error && !modalOpen" role="alert">{{ error }}
      <button class="link" @click="run(() => load())">刷新项目</button>
    </p>
    <section v-if="projects.total === 0 && !error" class="empty">
      <Books class="illustration"/>
      <h2>创建第一个学习项目</h2>
      <p>先设定目标，再上传 PDF、Markdown 或 TXT 资料。</p>
      <button class="primary" :disabled="busy" @click="open()">开始规划 <ArrowRight /></button>
    </section>
    <div v-else class="grid">
      <button v-for="item in projects.items" :key="item.id" class="tile" :disabled="busy" @click="open(item.id)">
        <span class="bar"><i><Layers v-if="item.options.handbook && item.options.quiz"/><BookOpen v-else-if="item.options.handbook"/><FileText v-else/></i>
          <span class="badge" :data-state="item.status">{{ statusNames[item.status] || item.status }}</span>
        </span>
        <strong>{{ item.title }}</strong>
        <span class="excerpt">{{ item.goal }}</span>
        <span class="card-info"><span v-if="item.options.handbook"><BookOpen/>学习手册</span>
          <span v-if="item.options.quiz"><FileText/>{{item.delivered!=null?item.delivered+' / ':'计划 '}}{{item.requested}} 题</span>
        </span>
        <span class="meta bar"><span><CalendarDays/>{{ date.format(new Date(item.updatedAt)) }}</span>
          <b>{{nextSteps[item.status]||'查看进度'}} <ArrowRight/></b>
        </span>
      </button>
    </div>
    <div class="pager" v-if="projects.total > projects.size">
      <button class="icon" aria-label="上一页" :disabled="busy || projects.page === 1"
        @click="run(() => load(projects.page - 1))"><ChevronLeft /></button>
      {{ projects.page }} / {{ Math.ceil(projects.total / projects.size) }}
      <button class="icon" aria-label="下一页" :disabled="busy || projects.page * projects.size >= projects.total"
        @click="run(() => load(projects.page + 1))"><ChevronRight /></button>
    </div>
    <dialog ref="dialog" :class="{detail:current && !deleting}" aria-labelledby="modal-title" @cancel.prevent="!busy && !working && closeDialog()">
      <div class="bar dialog-title">
        <h2 id="modal-title" :title="current?.title">{{ current ? (deleting ? '删除项目？' : current.title) : '新建项目' }}</h2>
        <button class="icon" aria-label="关闭" :disabled="busy || working" @click="closeDialog"><X /></button>
      </div>
      <p v-if="error" role="alert">{{ error }}</p>
      <template v-if="current">
        <h3 v-if="deleting">{{ current.title }}</h3>
        <template v-if="deleting">
          <p>确认后，该项目将从工作台移除。</p>
          <div class="actions">
            <button :disabled="busy" @click="deleting = false">取消</button>
            <button class="danger" :disabled="busy" @click="remove">确认删除</button>
          </div>
        </template>
        <template v-else>
          <details class="context"><summary>项目目标与初始设置</summary>
          <p class="goal">{{ current.title }}<br>{{ current.goal }}</p>
          <div class="outputs">
            <small>初始目标</small>
            <span v-if="current.options.handbook"><BookOpen />手册 · {{ current.options.targetWords }} 字</span>
            <span v-if="current.options.quiz"><FileText />题库 · {{ current.options.questionCount }} 题</span>
          </div>
          </details>
          <Materials :project="current" :owner="user" @working="working = $event" />
          <div class="actions bar">
            <button class="remove" :disabled="busy || working" @click="deleting = true"><Trash2 />删除项目</button>
            <button :disabled="working" @click="closeDialog">完成</button>
          </div>
        </template>
      </template>
      <form v-else @submit.prevent="save">
        <label>项目名称<input v-model.trim="draft.title" maxlength="120" required placeholder="例如，JVM 面试复习" autofocus /></label>
        <label>学习目标<textarea v-model.trim="draft.goal" maxlength="2000" required rows="3" placeholder="希望学什么？哪些知识点需要重点掌握？"></textarea></label>
        <fieldset>
          <legend>计划产物</legend>
          <div class="choice">
            <label><input type="checkbox" v-model="draft.options.handbook" />学习手册</label>
            <span v-if="draft.options.handbook"><input v-model.number="draft.options.targetWords" type="number" required min="1" max="100000" aria-label="目标字数" /> 字</span>
          </div>
          <div class="choice">
            <label><input type="checkbox" v-model="draft.options.quiz" />练习题库</label>
            <span v-if="draft.options.quiz"><input v-model.number="draft.options.questionCount" type="number" required min="1" max="100" aria-label="题目数量" /> 题</span>
          </div>
        </fieldset>
        <p v-if="!draft.options.handbook && !draft.options.quiz">请至少选择一种产物</p>
        <div class="actions">
          <button type="button" :disabled="busy" @click="closeDialog">取消</button>
          <button class="primary" :disabled="busy || !(draft.options.handbook || draft.options.quiz) || !draft.title || !draft.goal"><Check />保存草稿</button>
        </div>
      </form>
    </dialog>
  </main>
</template>
