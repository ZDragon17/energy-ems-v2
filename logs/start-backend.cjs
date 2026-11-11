const { spawn } = require('child_process')
const fs = require('fs')
const path = require('path')

const cwd = path.resolve(__dirname, '..', 'backend')
const log = path.resolve(__dirname, 'backend-dev.log')
const out = fs.openSync(log, 'a')

// mvn.cmd 必须通过 cmd.exe 启动；detached + stdio ignore 让进程完全脱离 node/bash 作业树
const child = spawn(
  'cmd.exe',
  ['/c', 'D:\\Soft\\apache-maven-3.9.5\\bin\\mvn.cmd spring-boot:run -Dspring-boot.run.profiles=dev'],
  { cwd, detached: true, stdio: ['ignore', out, out], windowsHide: true }
)
child.unref()
fs.closeSync(out)
console.log('backend pid=' + child.pid)
