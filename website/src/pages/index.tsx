import type {ReactNode} from 'react';
import Link from '@docusaurus/Link';
import Layout from '@theme/Layout';
import Heading from '@theme/Heading';
import Mermaid from '@theme/Mermaid';

import styles from './index.module.css';

type Card = {tag: string; title: string; body: string; to: string};

const services: Card[] = [
  {
    tag: 'Go · Voting Core',
    title: 'Voting Service',
    body: 'Nhận vote trong một transaction: idempotency, quota, ledger, outbox. Điều phối paid vote saga, projection và finalization.',
    to: '/docs/voting-service/overview',
  },
  {
    tag: 'Spring Boot',
    title: 'Campaign Service',
    body: 'Campaign aggregate, state machine, scheduler theo DB clock, rule set có version, publish snapshot qua outbox.',
    to: '/docs/campaign-service/overview',
  },
  {
    tag: 'Spring Boot',
    title: 'Credit Service',
    body: 'Account, ledger append-only, reservation idempotent; capture/release theo event, expiry hỏi lại Voting Core.',
    to: '/docs/credit-service/overview',
  },
  {
    tag: 'Java · shared',
    title: 'Platform Common',
    body: 'Outbox writer/relay, event envelope, Kafka error policy (poison → DLQ), error format chung.',
    to: '/docs/platform-common/overview',
  },
];

const topics: Card[] = [
  {tag: 'Database', title: 'Concurrency patterns', body: 'Conditional upsert, SAVEPOINT, SKIP LOCKED, advisory lock, transaction_timeout.', to: '/docs/database/concurrency-patterns'},
  {tag: 'Database', title: 'Schemas & ownership', body: 'Mỗi bounded context một schema, ER diagram từng schema.', to: '/docs/database/schemas'},
  {tag: 'Testing', title: 'Testing strategy', body: 'Unit → integration trên Postgres/Kafka/Redis thật → e2e → smoke → load → chaos.', to: '/docs/testing/strategy'},
  {tag: 'Kiến trúc', title: 'End-to-end flows', body: 'Sequence diagram cho free vote, paid vote saga và finalization.', to: '/docs/architecture/flows'},
  {tag: 'Vận hành', title: 'Runbook & metrics', body: 'Process, metric, alert và cách xử lý sự cố đã kiểm chứng.', to: '/docs/operations/runbook'},
  {tag: 'Ôn tập', title: 'Câu hỏi & checklist', body: 'Câu hỏi ôn tập theo module và checklist khi review code.', to: '/docs/review/questions'},
];

const path: {title: string; to: string}[] = [
  {title: 'Tổng quan & kiến trúc', to: '/docs/getting-started/overview'},
  {title: 'Vote acceptance + idempotency + quota', to: '/docs/voting-service/vote-acceptance'},
  {title: 'Outbox → Kafka → projection', to: '/docs/voting-service/outbox'},
  {title: 'Campaign lifecycle & snapshot', to: '/docs/campaign-service/lifecycle'},
  {title: 'Paid vote saga (Go + Credit)', to: '/docs/voting-service/paid-vote-saga'},
  {title: 'Finalization & corrections', to: '/docs/voting-service/finalization'},
];

const stats: {value: string; label: string}[] = [
  {value: '3,392 req/s', label: 'free votes, p99 63.5 ms (laptop)'},
  {value: '4,000 / 4,000', label: '200 actors × quota 20, không vượt'},
  {value: '0', label: 'deadlock trong mọi load run'},
  {value: '91,801 = 91,801', label: 'ledger = projection = Redis sau chaos'},
];

const systemDiagram = `flowchart LR
  client([Client]) -->|POST /votes| api[voting-api<br/>Go]
  api -->|1 txn| pg[(PostgreSQL<br/>voting schema)]
  api -. reserve .-> credit[credit-service<br/>Spring]
  pg -->|outbox| relay[outbox-relay]
  relay --> kafka{{Kafka}}
  kafka --> proj[ranking-projector]
  proj --> rpg[(ranking schema)]
  proj --> redis[(Redis)]
  kafka --> credit
  campaign[campaign-service<br/>Spring] -->|outbox snapshot| kafka
  kafka --> sync[campaign-sync] --> pg
  kafka --> fin[finalizer] --> pg`;

function CardGrid({items}: {items: Card[]}): ReactNode {
  return (
    <div className={styles.grid}>
      {items.map((c) => (
        <Link key={c.title} className={styles.card} to={c.to}>
          <div className={styles.cardTag}>{c.tag}</div>
          <div className={styles.cardTitle}>{c.title}</div>
          <p className={styles.cardBody}>{c.body}</p>
        </Link>
      ))}
    </div>
  );
}

export default function Home(): ReactNode {
  return (
    <Layout title="Study guide" description="Votee: tài liệu học và review theo từng service, module">
      <header className={styles.hero}>
        <div className="container">
          <span className={styles.eyebrow}>Votee study guide</span>
          <Heading as="h1" className={styles.title}>
            Voting engine đúng <span className={styles.titleAccent}>dưới concurrency</span>
          </Heading>
          <p className={styles.subtitle}>
            Tài liệu học và review Votee theo từng service và module: design, code, database, testing.
            Mọi trang module có cùng bố cục: bài toán → thiết kế → invariants → DB → code → failure modes → test → ôn tập.
          </p>
          <div className={styles.actions}>
            <Link className="button button--primary button--lg" to="/docs/getting-started/overview">
              Bắt đầu đọc
            </Link>
            <Link className="button button--secondary button--lg" to="/docs/getting-started/how-to-read">
              Lộ trình học
            </Link>
            <Link className="button button--outline button--primary button--lg" to="/reference/architecture">
              Reference (EN)
            </Link>
          </div>
          <div className={styles.stats}>
            {stats.map((s) => (
              <div key={s.label} className={styles.stat}>
                <div className={styles.statValue}>{s.value}</div>
                <div className={styles.statLabel}>{s.label}</div>
              </div>
            ))}
          </div>
        </div>
      </header>

      <main>
        <section className={styles.section}>
          <div className="container">
            <Heading as="h2" className={styles.sectionTitle}>Hệ thống trong một hình</Heading>
            <p className={styles.sectionLead}>
              PostgreSQL là source of truth. Kafka và Redis chỉ phân phối và tăng tốc đọc; chúng không bao giờ quyết định một vote có hợp lệ hay không.
            </p>
            <div className={styles.diagram}>
              <Mermaid value={systemDiagram} />
            </div>
          </div>
        </section>

        <section className={styles.section}>
          <div className="container">
            <Heading as="h2" className={styles.sectionTitle}>Services</Heading>
            <p className={styles.sectionLead}>Mỗi service có trang overview và các trang module chi tiết.</p>
            <CardGrid items={services} />
          </div>
        </section>

        <section className={styles.section}>
          <div className="container">
            <Heading as="h2" className={styles.sectionTitle}>Lộ trình học đề xuất</Heading>
            <p className={styles.sectionLead}>Đi theo thứ tự này: mỗi bước dựa trên khái niệm của bước trước.</p>
            <div className={styles.path}>
              {path.map((p) => (
                <Link key={p.title} className={styles.step} to={p.to}>
                  {p.title}
                </Link>
              ))}
            </div>
          </div>
        </section>

        <section className={styles.section} style={{paddingBottom: '4rem'}}>
          <div className="container">
            <Heading as="h2" className={styles.sectionTitle}>Chủ đề xuyên suốt</Heading>
            <p className={styles.sectionLead}>Database, testing, vận hành và ôn tập: đọc song song với các service.</p>
            <CardGrid items={topics} />
          </div>
        </section>
      </main>
    </Layout>
  );
}
