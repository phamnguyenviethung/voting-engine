import type {ReactNode} from 'react';
import Link from '@docusaurus/Link';
import Layout from '@theme/Layout';
import Heading from '@theme/Heading';
import Mermaid from '@theme/Mermaid';

import styles from './index.module.css';

type Card = {tag: string; title: string; body: string; to: string};

const services: Card[] = [
  {
    tag: 'Spring Boot',
    title: 'Identity Service',
    body: 'Account, xác minh email/SĐT, access token RS256, JWKS và xoay khoá. Các service khác xác thực token cục bộ.',
    to: '/docs/identity-service/overview',
  },
  {
    tag: 'Spring Boot',
    title: 'Campaign Service',
    body: 'Campaign aggregate, state machine, scheduler theo DB clock, rule set có version, publish snapshot qua outbox.',
    to: '/docs/campaign-service/overview',
  },
  {
    tag: 'Go · Voting Core',
    title: 'Voting Service',
    body: 'Nhận vote trong một transaction: idempotency, quota, ledger, outbox. Điều phối paid vote saga, projection và finalization.',
    to: '/docs/voting-service/overview',
  },
  {
    tag: 'Spring Boot',
    title: 'Payment Service',
    body: 'Order với snapshot giá, webhook, chargeback, reconciliation; phát sự kiện PaymentConfirmed.',
    to: '/docs/payment-service/overview',
  },
  {
    tag: 'Spring Boot',
    title: 'Credit Service',
    body: 'Credit theo (account, campaign), ledger append-only, reservation idempotent, refund.',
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
  {tag: 'Nghiệp vụ', title: 'Quy tắc nghiệp vụ', body: 'Vote, quota, vòng đời campaign, truy cập, credit, xếp hạng và hiệu chỉnh.', to: '/docs/business/rules'},
  {tag: 'Kiến trúc', title: 'End-to-end flows', body: 'Sequence diagram cho free vote, paid vote saga và finalization.', to: '/docs/architecture/flows'},
  {tag: 'Database', title: 'Schemas & ownership', body: 'Mỗi bounded context một schema, ER diagram từng schema.', to: '/docs/database/schemas'},
  {tag: 'Database', title: 'Concurrency patterns', body: 'Conditional upsert, SAVEPOINT, SKIP LOCKED, advisory lock, transaction_timeout.', to: '/docs/database/concurrency-patterns'},
  {tag: 'Kiểm thử', title: 'Testing strategy', body: 'Unit, integration trên Postgres/Kafka/Redis thật, e2e, smoke, load, chaos.', to: '/docs/testing/strategy'},
  {tag: 'Vận hành', title: 'Runbook & metrics', body: 'Process, metric, alert và cách xử lý sự cố đã kiểm chứng.', to: '/docs/operations/runbook'},
];

const path: {title: string; to: string}[] = [
  {title: 'Tổng quan Votee', to: '/docs/getting-started/overview'},
  {title: 'Phạm vi & quy tắc nghiệp vụ', to: '/docs/business/scope-and-actors'},
  {title: 'Kiến trúc: overview', to: '/docs/architecture/overview'},
  {title: 'Vote acceptance, idempotency, quota', to: '/docs/voting-service/vote-acceptance'},
  {title: 'Outbox, Kafka, projection', to: '/docs/voting-service/outbox'},
  {title: 'Campaign lifecycle & snapshot', to: '/docs/campaign-service/lifecycle'},
  {title: 'Paid vote saga', to: '/docs/voting-service/paid-vote-saga'},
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
    <Layout title="Tài liệu kỹ thuật" description="Votee: tài liệu nghiệp vụ, kiến trúc và thiết kế chi tiết của hệ thống bình chọn">
      <header className={styles.hero}>
        <div className="container">
          <span className={styles.eyebrow}>Tài liệu kỹ thuật Votee</span>
          <Heading as="h1" className={styles.title}>
            Voting engine đúng <span className={styles.titleAccent}>dưới concurrency</span>
          </Heading>
          <p className={styles.subtitle}>
            Tài liệu nghiệp vụ, kiến trúc và thiết kế chi tiết của Votee, đi từ phạm vi và quy tắc nghiệp vụ
            đến giải pháp kỹ thuật, code, cơ sở dữ liệu và kiểm thử.
          </p>
          <div className={styles.actions}>
            <Link className="button button--primary button--lg" to="/docs/getting-started/overview">
              Bắt đầu đọc
            </Link>
            <Link className="button button--secondary button--lg" to="/docs/getting-started/how-to-read">
              Hướng dẫn đọc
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
            <p className={styles.sectionLead}>Mỗi service có trang overview và các trang chi tiết, sắp xếp theo luồng nghiệp vụ.</p>
            <CardGrid items={services} />
          </div>
        </section>

        <section className={styles.section}>
          <div className="container">
            <Heading as="h2" className={styles.sectionTitle}>Lộ trình đọc đề xuất</Heading>
            <p className={styles.sectionLead}>Thứ tự từ tổng quan đến chi tiết: mỗi bước dựa trên khái niệm của bước trước.</p>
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
            <Heading as="h2" className={styles.sectionTitle}>Nghiệp vụ, dữ liệu, kiểm thử và vận hành</Heading>
            <p className={styles.sectionLead}>Các chủ đề xuyên suốt, đọc song song với trang của từng service.</p>
            <CardGrid items={topics} />
          </div>
        </section>
      </main>
    </Layout>
  );
}
