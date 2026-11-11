// R183 cleanup: delete test rule (metric=soc, threshold=90)
async function run() {
  // Login
  const loginRes = await fetch('http://localhost:8081/api/auth/login', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username: 'admin', password: 'admin123' })
  })
  const loginData = await loginRes.json()
  const token = loginData.data.token

  // Get all rules
  const rulesRes = await fetch('http://localhost:8081/api/alert/rules?pageNum=1&pageSize=200', {
    headers: { Authorization: 'Bearer ' + token }
  })
  const rulesData = await rulesRes.json()
  const records = (rulesData.data && rulesData.data.records) ? rulesData.data.records : (rulesData.data || [])

  // Find test rule (metric=soc, threshold=90)
  const testRule = records.find(r => r.metric === 'soc' && Number(r.threshold) === 90)
  if (testRule) {
    console.log('Found test rule:', { id: testRule.id, siteId: testRule.siteId, metric: testRule.metric, threshold: testRule.threshold, level: testRule.level })
    const delRes = await fetch(`http://localhost:8081/api/alert/rules/${testRule.id}`, {
      method: 'DELETE',
      headers: { Authorization: 'Bearer ' + token }
    })
    const delData = await delRes.json()
    console.log('Delete result:', delData.code === 0 ? 'OK' : 'FAIL', delData.message || '')
  } else {
    console.log('Test rule not found')
  }

  // Check #230
  const rule230 = records.find(r => r.id === 230)
  console.log('Rule #230 exists:', rule230 ? 'YES' : 'NO')
}

run().catch(e => { console.error('FAILED:', e.message); process.exit(1) })
