import { useState } from 'react'
import { core } from './api'
import { formatDate, machineName, routePoll } from './display'
import { useResource } from './hooks'
import { Resource, Status } from './ui'

export default function AgentPanel({ equipment }) {
  const [expanded, setExpanded] = useState(true)

  return <div className="system-grid agent-panel">
    <section className="content-card">
      <div className="section-heading">
        <h2>Analiza agentului</h2>
        <div className="agent-controls">
          <button type="button" className="secondary-btn" aria-expanded={expanded} aria-controls="agent-results"
            onClick={() => setExpanded(!expanded)}>{expanded ? 'Minimizează' : 'Extinde'}</button>
          <a className="secondary-btn" href="#dashboard">Închide</a>
        </div>
      </div>
      <p>Agentul analizează defecțiunile și neprezentările și poate trimite propuneri spre aprobare. Interfața de conversație nu este disponibilă.</p>
      <div id="agent-results" hidden={!expanded}>
        {expanded && <PendingProposals equipment={equipment} />}
      </div>
    </section>
  </div>
}

function PendingProposals({ equipment }) {
  const pending = useResource((signal) => core.proposals('PENDING', signal), 'PENDING', routePoll)
  const source = pending.error ? { ...pending, error: 'Propunerile agentului nu pot fi încărcate momentan.' } : pending
  return <>
    <div className="section-heading">
      <h3>Propuneri în așteptare</h3>
      <button type="button" className="secondary-btn" onClick={pending.refresh} disabled={pending.loading}>Actualizează propunerile</button>
    </div>
    <Resource source={source} empty="Nu există propuneri în așteptare.">{(items) =>
      <ul className="record-list">{items.slice(0, 3).map((proposal) => <li key={proposal.id}>
        <strong>{proposal.kind === 'MAINTENANCE'
          ? `Mentenanță · ${machineName(equipment, proposal.targetId)}`
          : `Penalizare · Utilizator #${proposal.targetId}`}</strong>
        <p>{proposal.reason}</p>
        <small>#{proposal.id} · {formatDate(proposal.createdAt)}</small> <Status value={proposal.status} />
      </li>)}</ul>}</Resource>
    <a className="secondary-btn" href="#proposals">Deschide registrul propunerilor</a>
  </>
}
