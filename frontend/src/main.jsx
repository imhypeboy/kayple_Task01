import React, { useEffect, useId, useRef, useState } from 'react'
import { createRoot } from 'react-dom/client'
import './style.css'

const weekdays = ['일', '월', '화', '수', '목', '금', '토']
const time = hour => `${String(hour).padStart(2, '0')}:00`
const localDay = value => new Date(`${value}T00:00:00Z`)
const todayInSeoul = () => new Intl.DateTimeFormat('sv-SE', { timeZone: 'Asia/Seoul' }).format(new Date())
const addDays = (value, days) => new Date(localDay(value).getTime() + days * 86400000).toISOString().slice(0, 10)
const prettyDate = value => {
  const date = localDay(value)
  return `${date.getUTCMonth() + 1}월 ${date.getUTCDate()}일(${weekdays[date.getUTCDay()]})`
}
const appointment = (date, hour) => `${prettyDate(date)} ${time(hour)}`
const prettyPhone = phone => phone.replace(/^(010)(\d{4})(\d{4})$/, '$1-$2-$3')

function makeError(message, field) {
  return Object.assign(new Error(message), { field })
}

let csrf
async function api(path, { body, signal, retry = true } = {}) {
  const options = { signal, credentials: 'same-origin' }
  if (body !== undefined) {
    csrf ??= await api('/csrf')
    options.method = 'POST'
    options.headers = { 'Content-Type': 'application/json', [csrf.header]: csrf.token }
    options.body = JSON.stringify(body)
  }
  let response
  try {
    response = await fetch(`/api${path}`, options)
  } catch (error) {
    if (error.name === 'AbortError') throw error
    throw Object.assign(new Error('네트워크 오류가 발생했습니다. 잠시 후 다시 시도해 주세요.'), { network: true })
  }
  if (response.status === 403 && body !== undefined && retry) {
    csrf = undefined
    return api(path, { body, signal, retry: false })
  }
  const data = await response.json().catch(() => null)
  if (!response.ok) {
    const error = makeError(data?.message ?? '요청을 처리할 수 없습니다. 다시 시도해 주세요.', data?.field)
    error.status = response.status
    throw error
  }
  return data
}

function Alert({ error }) {
  return error && <p className="alert" role="alert">{error.message}</p>
}

function Toast({ notification, clear }) {
  useEffect(() => {
    if (!notification) return
    const timer = setTimeout(() => clear(null), 3000)
    return () => clearTimeout(timer)
  }, [notification, clear])
  return notification && <p className={`toast toast-${notification.type}`}
    role={notification.type === 'error' ? 'alert' : 'status'}>{notification.message}</p>
}

function LoadingButton({ pending, pendingText, children, ...props }) {
  return <button {...props} disabled={pending} aria-busy={pending}>
    {pending ? <><span className="spinner" aria-hidden="true" />{pendingText}</> : children}
  </button>
}

function Field({ label, error, ...props }) {
  const id = useId()
  const messageId = `${id}-error`
  return <div className="field">
    <label htmlFor={id}>{label}</label>
    <input id={id} {...props} aria-invalid={Boolean(error)} aria-describedby={error ? messageId : undefined} />
    {error && <span className="field-error" id={messageId} role="alert">{error.message}</span>}
  </div>
}

function Header({ admin = false, action, label }) {
  return <header className="top"><a className="brand" href={admin ? '/admin' : '/'}>{admin ? '상담 예약 관리자' : '상담 예약'}</a>
    {action && <button className="text-button" onClick={action}>{label}</button>}
  </header>
}

function ReservationApp() {
  const [view, setView] = useState('calendar')
  const [date, setDate] = useState('')
  const [hour, setHour] = useState(null)
  const [calendar, setCalendar] = useState(null)
  const [calendarError, setCalendarError] = useState(null)
  const [calendarVersion, setCalendarVersion] = useState(0)
  const [slotsLoading, setSlotsLoading] = useState(true)
  const [form, setForm] = useState({ name: '', phone: '' })
  const [error, setError] = useState(null)
  const [toast, setToast] = useState(null)
  const [saving, setSaving] = useState(false)
  const [receipt, setReceipt] = useState(null)

  useEffect(() => {
    if (view !== 'calendar') return
    const controller = new AbortController()
    api(`/slots${date ? `?date=${date}` : ''}`, { signal: controller.signal })
      .then(result => { setCalendar(result); setCalendarError(null) })
      .catch(failure => {
        if (controller.signal.aborted) return
        setCalendarError(failure)
        if (failure.network) setToast({ type: 'error', message: failure.message })
      })
      .finally(() => { if (!controller.signal.aborted) setSlotsLoading(false) })
    return () => controller.abort()
  }, [view, date, calendarVersion])

  function go(next) {
    setError(null)
    setView(next)
  }

  function changeDate(value) {
    if (value === date) return
    setSlotsLoading(true)
    setDate(value)
    setHour(null)
    setCalendarError(null)
  }

  function home() {
    changeDate('')
    setHour(null)
    setSlotsLoading(true)
    setCalendarError(null)
    setForm({ name: '', phone: '' })
    setCalendarVersion(value => value + 1)
    go('calendar')
  }

  async function reserve(event) {
    event.preventDefault()
    if (saving) return
    setError(null)
    setSaving(true)
    try {
      const booking = await api('/reservations', { body: { date, hour, ...form } })
      setReceipt(booking)
      go('done')
    } catch (failure) {
      if (failure.status === 409) {
        setToast({ type: 'error', message: failure.message })
        setHour(null)
        setSlotsLoading(true)
        go('calendar')
      } else if (failure.network) {
        setToast({ type: 'error', message: failure.message })
      } else {
        setError(failure)
      }
    } finally {
      setSaving(false)
    }
  }

  const currentDate = date || calendar?.date
  const loaded = !slotsLoading && !calendarError && calendar?.date === currentDate ? calendar : null
  const canContinue = loaded?.slots.some(slot => slot.hour === hour && slot.status === 'OPEN')

  return <>
    <Header action={view === 'lookup' ? home : () => go('lookup')} label={view === 'lookup' ? '예약하기' : '내 예약 확인'} />
    <Toast notification={toast} clear={setToast} />
    <main className="page">
      {view === 'calendar' && <>
        <h1>상담 예약하기</h1>
        <p className="subtitle">원하시는 날짜와 시간을 선택해 주세요.</p>
        <Alert error={calendarError} />
        {calendarError && <button className="secondary" onClick={home}>다시 불러오기</button>}
        <h2>날짜 선택</h2>
        <div className="dates" role="group" aria-label="날짜 선택">
          {calendar && Array.from({ length: 7 }, (_, offset) => addDays(calendar.today, offset)).map(day => {
            const value = localDay(day)
            return <button key={day} className={currentDate === day ? 'selected' : ''} aria-pressed={currentDate === day}
              onClick={() => changeDate(day)}>
              <small>{weekdays[value.getUTCDay()]}</small>{value.getUTCMonth() + 1}.{value.getUTCDate()}
              {currentDate === day && <span className="selected-check" aria-hidden="true">✓</span>}
            </button>
          })}
        </div>
        <h2>시간 선택</h2>
        <div className="times" role="group" aria-label="시간 선택" aria-busy={slotsLoading}>
          {slotsLoading && Array.from({ length: 7 }, (_, index) => <span className="slot-skeleton" key={index} aria-hidden="true" />)}
          {loaded?.slots.map(slot => <button key={slot.hour} disabled={slot.status !== 'OPEN'}
            className={hour === slot.hour ? 'selected' : ''} aria-pressed={hour === slot.hour}
            onClick={() => setHour(slot.hour)}>{time(slot.hour)}
            {hour === slot.hour && <span className="selected-check" aria-hidden="true">✓</span>}
            {slot.status !== 'OPEN' && <small>{slot.status === 'BOOKED' ? '마감' : '종료'}</small>}
          </button>)}
        </div>
        <div className="selection"><span>선택한 일정</span><strong>{hour !== null && currentDate ? appointment(currentDate, hour) : '날짜와 시간을 선택해 주세요'}</strong></div>
        <button className="primary full" disabled={!canContinue} onClick={() => { setDate(currentDate); go('details') }}>다음</button>
      </>}

      {view === 'details' && <>
        <Alert error={error && !['name', 'phone'].includes(error.field) ? error : null} />
        <h1>예약 정보 입력</h1>
        <p className="subtitle">예약에 필요한 정보를 입력해 주세요.</p>
        <div className="selection highlight"><span>예약 일정</span><strong>{appointment(date, hour)}</strong>
          <button className="text-button blue" disabled={saving} onClick={() => { setHour(null); setSlotsLoading(true); go('calendar') }}>변경</button>
        </div>
        <form onSubmit={reserve} noValidate>
          <Field label="이름" name="name" placeholder="홍길동" autoComplete="name" maxLength={50} value={form.name}
            onChange={event => setForm({ ...form, name: event.target.value })} error={error?.field === 'name' && error} />
          <Field label="연락처" name="phone" placeholder="010-1234-5678" autoComplete="tel" inputMode="tel" value={form.phone}
            onChange={event => setForm({ ...form, phone: event.target.value })} error={error?.field === 'phone' && error} />
          <LoadingButton className="primary full loading-button" pending={saving} pendingText="예약 중…">예약하기</LoadingButton>
        </form>
      </>}

      {view === 'done' && <>
        <div className="confirmation"><span className="check" aria-hidden="true">✓</span>
          <h1>예약이 완료되었습니다</h1><p className="subtitle">입력하신 연락처로 예약 안내 문자를 보내드립니다.</p></div>
        <dl className="details">
          <div><dt>예약 상태</dt><dd>확정</dd></div>
          <div><dt>예약 일정</dt><dd>{appointment(receipt.date, receipt.hour)}</dd></div>
          <div><dt>이름</dt><dd>{receipt.name}</dd></div>
          <div><dt>연락처</dt><dd>{prettyPhone(receipt.phone)}</dd></div>
        </dl>
        <div className="split"><button className="secondary" onClick={() => go('lookup')}>내 예약 확인</button>
          <button className="primary" onClick={home}>처음으로</button></div>
      </>}

      {view === 'lookup' && <Lookup initialPhone={receipt ? prettyPhone(receipt.phone) : ''} notify={setToast} />}
    </main>
  </>
}

function Lookup({ initialPhone, notify }) {
  const [phone, setPhone] = useState(initialPhone)
  const [results, setResults] = useState(null)
  const [searchedPhone, setSearchedPhone] = useState('')
  const [error, setError] = useState(null)
  const [pending, setPending] = useState(false)
  const [target, setTarget] = useState(null)

  async function lookup(event) {
    event.preventDefault()
    if (pending) return
    setPending(true)
    setError(null)
    setResults(null)
    try {
      setResults(await api('/reservations/lookup', { body: { phone } }))
      setSearchedPhone(phone)
    } catch (failure) {
      if (failure.network) notify({ type: 'error', message: failure.message })
      else setError(failure)
    } finally {
      setPending(false)
    }
  }

  async function cancel() {
    if (pending) return
    setPending(true)
    setError(null)
    try {
      await api(`/reservations/${target.id}/cancel`, { body: { phone: searchedPhone } })
      setResults(results.filter(item => item.id !== target.id))
      notify({ type: 'success', message: '예약이 취소되었습니다.' })
      setTarget(null)
    } catch (failure) {
      setError(failure)
      if (failure.network) notify({ type: 'error', message: failure.message })
    } finally {
      setPending(false)
    }
  }

  return <>
    <h1>내 예약 확인</h1>
    <p className="subtitle">예약할 때 입력한 연락처로 조회할 수 있습니다.</p>
    <form className="lookup-form" onSubmit={lookup} noValidate>
      <Field label="연락처" name="phone" placeholder="010-1234-5678" autoComplete="tel" inputMode="tel"
        value={phone} onChange={event => setPhone(event.target.value)} error={error?.field === 'phone' && error} />
      <LoadingButton className="primary loading-button" pending={pending && !target} pendingText="조회 중…">조회</LoadingButton>
    </form>
    {!target && error?.field !== 'phone' && <Alert error={error} />}
    <h2>예약 내역</h2>
    {results === null && <p className="empty">{pending ? '예약을 조회하고 있습니다…' : '연락처를 입력해 예약을 조회해 주세요.'}</p>}
    {results?.length === 0 && <p className="empty">해당 연락처로 예약된 내역이 없습니다.</p>}
    {results?.map(item => <article className="result" key={item.id}>
      <div><strong>{appointment(item.date, item.hour)}</strong> <span className="badge sent">예약 확정</span><p>{item.name}</p></div>
      <button className="danger-outline" onClick={() => { setError(null); setTarget(item) }}>취소</button>
    </article>)}
    {target && <CancelDialog target={target} error={error} pending={pending} onClose={() => setTarget(null)} onConfirm={cancel} />}
  </>
}

function CancelDialog({ target, error, pending, onClose, onConfirm }) {
  const dialog = useRef(null)
  useEffect(() => { dialog.current.showModal() }, [])
  return <dialog ref={dialog} aria-labelledby="cancel-title" onCancel={event => { event.preventDefault(); if (!pending) onClose() }}>
    <h2 id="cancel-title">{appointment(target.date, target.hour)} 예약을 취소하시겠습니까?</h2>
    <Alert error={error} />
    <div className="split"><button className="secondary" onClick={onClose} disabled={pending} autoFocus>닫기</button>
      <LoadingButton className="danger loading-button" onClick={onConfirm} pending={pending} pendingText="취소 처리 중…">취소하기</LoadingButton></div>
  </dialog>
}

function AdminApp() {
  const [authenticated, setAuthenticated] = useState(null)
  const [credentials, setCredentials] = useState({ username: '', password: '' })
  const [day, setDay] = useState(todayInSeoul)
  const [rows, setRows] = useState(null)
  const [error, setError] = useState(null)
  const [toast, setToast] = useState(null)
  const [pending, setPending] = useState(false)

  useEffect(() => {
    api('/admin/session').then(() => setAuthenticated(true)).catch(failure => {
      if (failure.status !== 401) setError(failure)
      setAuthenticated(false)
    })
  }, [])

  useEffect(() => {
    if (!authenticated || !day) return
    const controller = new AbortController()
    let loading = false
    const load = async () => {
      if (loading) return
      loading = true
      try {
        const data = await api(`/admin/reservations?date=${encodeURIComponent(day)}`, { signal: controller.signal })
        setRows(data)
        setError(null)
      } catch (failure) {
        if (failure.name === 'AbortError') return
        if (failure.status === 401) setAuthenticated(false)
        else setError(failure)
      } finally {
        loading = false
      }
    }
    setRows(null)
    load()
    const interval = setInterval(load, 5000)
    return () => { controller.abort(); clearInterval(interval) }
  }, [authenticated, day])

  async function session(event, login) {
    event?.preventDefault()
    if (pending) return
    setPending(true)
    setError(null)
    try {
      await api(login ? '/admin/login' : '/admin/logout', { body: login ? credentials : {} })
      csrf = undefined
      setAuthenticated(login)
      setCredentials({ username: '', password: '' })
    } catch (failure) {
      if (failure.network) setToast({ type: 'error', message: failure.message })
      else setError(failure)
    } finally {
      setPending(false)
    }
  }

  return <>
    <Header admin label="로그아웃" action={authenticated ? () => session(null, false) : null} />
    <Toast notification={toast} clear={setToast} />
    {authenticated === null && <main className="page"><p role="status">로그인 상태를 확인하고 있습니다…</p></main>}
    {authenticated === false && <main className="page login">
      <h1>관리자 로그인</h1>
      {error?.field !== 'password' && <Alert error={error} />}
      <form onSubmit={event => session(event, true)}>
        <Field label="아이디" name="username" autoComplete="username" placeholder="admin" required value={credentials.username}
          onChange={event => setCredentials({ ...credentials, username: event.target.value })} />
        <Field label="비밀번호" name="password" type="password" autoComplete="current-password" placeholder="비밀번호 입력" required
          value={credentials.password} onChange={event => setCredentials({ ...credentials, password: event.target.value })}
          error={error?.field === 'password' && error} />
        <LoadingButton className="primary full loading-button" pending={pending} pendingText="로그인 중…">로그인</LoadingButton>
      </form>
    </main>}
    {authenticated === true && <main className="page admin">
      <div className="admin-title"><h1>예약 관리</h1><input type="date" value={day} aria-label="조회할 날짜" onChange={event => setDay(event.target.value)} /></div>
      <Alert error={error} />
      <div className="table-scroll"><table>
        <thead><tr><th>시간</th><th>이름</th><th>연락처</th><th>예약 상태</th><th>예약 문자</th><th>취소 문자</th></tr></thead>
        <tbody>{day && rows?.map(({ reservation: item, cancelled, bookingSms, cancellationSms }) => <tr key={item.id}>
          <td>{time(item.hour)}</td><td>{item.name}</td><td>{prettyPhone(item.phone)}</td>
          <td><span className={`badge ${cancelled ? 'failed' : 'sent'}`}>{cancelled ? '취소' : '확정'}</span></td>
          <td><SmsStatus value={bookingSms} /></td><td><SmsStatus value={cancellationSms} /></td>
        </tr>)}</tbody>
      </table></div>
      {!day && <p className="empty">조회할 날짜를 선택해 주세요.</p>}
      {day && rows === null && !error && <p className="empty" role="status">예약을 불러오고 있습니다…</p>}
      {day && rows?.length === 0 && <p className="empty">이 날짜에 예약 내역이 없습니다.</p>}
    </main>}
  </>
}

function SmsStatus({ value }) {
  const text = { SENT: '발송 완료', PENDING: '대기', FAILED: '실패' }[value]
  return text ? <span className={`badge ${value.toLowerCase()}`}>{text}</span> : '—'
}

createRoot(document.getElementById('root')).render(location.pathname.replace(/\/$/, '') === '/admin' ? <AdminApp /> : <ReservationApp />)
