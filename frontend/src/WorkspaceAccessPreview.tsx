const salesEmail = 'onlinejudgebusiness@gmail.com';
const salesPhone = '+91 9099046674';

export default function WorkspaceAccessPreview() {
  return <section className="workspace-access-preview panel" aria-labelledby="workspace-access-heading">
    <span className="admin-kicker">PRIVATE WORKSPACE</span>
    <h2 id="workspace-access-heading">Your workspace is ready when access is activated</h2>
    <p>Workspace access is included with a subscription. Contact our team to choose a plan and have it activated for your account.</p>
    <ul>
      <li>Create private question banks for your team</li>
      <li>Build invitation-only assessments and review results</li>
      <li>Prepare code-debugging projects for candidates</li>
    </ul>
    <div className="workspace-access-actions">
      <a className="primary" href={`mailto:${salesEmail}?subject=Workspace%20subscription%20enquiry`}>Contact Sales</a>
      <a className="secondary" href="/pricing">View plans</a>
    </div>
    <div className="workspace-access-contact">
      <a href={`mailto:${salesEmail}`}>{salesEmail}</a>
      <a href={`tel:${salesPhone.replaceAll(' ', '')}`}>{salesPhone}</a>
    </div>
  </section>;
}
