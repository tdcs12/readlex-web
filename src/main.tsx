import { render } from 'preact'
import { useEffect } from 'preact/hooks'
import { dismiss, importFiles, messages, stack, type Msg, type Screen } from './app'
import { dicts } from './lib/dicts'
import { loadLang, t } from './lib/i18n'
import { library } from './lib/library'
import { checkOcr } from './lib/ocr'
import { readingTime } from './lib/reading'
import { store } from './lib/store'
import { loadModels } from './lib/translate'
import './style.css'
import { AchievementsScreen } from './ui/achievements'
import { Button } from './ui/kit'
import { MainScreen } from './ui/main'
import { ReaderScreen } from './ui/reader'
import { DictsScreen, SettingsScreen, VoicesScreen } from './ui/settings'
import { startTheme } from './ui/theme'

function View({ s }: { s: Screen }) {
  switch (s.name) {
    case 'reader':
      return <ReaderScreen s={s} />
    case 'settings':
      return <SettingsScreen />
    case 'dictionaries':
      return <DictsScreen />
    case 'voices':
      return <VoicesScreen />
    case 'achievements':
      return <AchievementsScreen />
    default:
      return <MainScreen />
  }
}

function Message({ m }: { m: Msg }) {
  useEffect(() => {
    const x = setTimeout(() => dismiss(m.id), m.action ? 7000 : 2500 + m.text.length * 30)
    return () => clearTimeout(x)
  }, [m.id])
  return (
    <div class="message" role="status" onClick={() => dismiss(m.id)}>
      <span>{m.text}</span>
      {m.action && <Button kind="text" onClick={() => (dismiss(m.id), m.onAction?.())}>{m.action}</Button>}
    </div>
  )
}

function App() {
  const all = stack.value
  const m = messages.value[0]
  return (
    <>
      {all.map((s, i) => (
        // the screens below keep their place (the page of the book under the settings)
        <div key={s.name === 'reader' ? s.name + s.opening : s.name + i} class="layer" hidden={i < all.length - 1} inert={i < all.length - 1}>
          <View s={s} />
        </div>
      ))}
      <div class={'messages' + (all.length > 1 ? ' low' : '')}>{m && <Message key={m.id} m={m} />}</div>
    </>
  )
}

async function start() {
  startTheme()
  await loadLang()
  try {
    await Promise.all([library.load(), store.load(), loadModels()])
  } catch (e) {
    console.error(e)
    document.getElementById('app')!.textContent = t('storage_failed')
    return
  }
  readingTime.start()
  render(<App />, document.getElementById('app')!)
  await dicts.load()
  void dicts.refresh()
  for (const b of library.books.value) checkOcr(b.id)
  if ('serviceWorker' in navigator && import.meta.env.PROD) void navigator.serviceWorker.register('sw.js')
}
void start()

// books dropped on the page (computers)
addEventListener('dragover', (e) => e.preventDefault())
addEventListener('drop', (e) => {
  e.preventDefault()
  void importFiles([...(e.dataTransfer?.files ?? [])])
})
// pinching would zoom the whole app in Safari
document.addEventListener('gesturestart', (e) => e.preventDefault())
