import { mkdirSync, writeFileSync } from 'node:fs'
import * as playwright from 'playwright-core'
import { preview } from 'vite'
mkdirSync('shots',{recursive:true})
const name=process.argv[2]
const server=await preview({preview:{port:4181}})
const b=await playwright[name].launch(process.env.BROWSER_PATH?{executablePath:process.env.BROWSER_PATH}:{})
const c=await b.newContext({...playwright.devices['iPhone 15'],locale:'hu-HU'});const p=await c.newPage();p.setDefaultTimeout(40000)
p.on('pageerror',e=>console.log('X PAGEERR',e.stack));p.on('console',m=>console.log('X console',m.text().slice(0,300)))
const shot=n=>p.screenshot({path:`shots/${name}-x-${n}.png`})
try{
await p.goto('http://localhost:4181/')
const add=async f=>{const [q]=await Promise.all([p.waitForEvent('filechooser'),p.locator('.empty .btn, .fab').first().click()]);await q.setFiles(f);await p.locator('.page').waitFor();await p.waitForTimeout(400);if(await p.locator('.tip .btn').count())await p.locator('.tip .btn').click();await p.waitForTimeout(300)}
await add('test/scan.pdf');await p.locator('.message .btn').click();await p.waitForTimeout(1500);console.log('X ocr',(await p.locator('.page-content').innerText()).slice(0,120));await shot('1ocr')
const box=await p.locator('.page p').first().boundingBox();for(let i=0;i<3;i++)await p.touchscreen.tap(box.x+70,box.y+14)
await p.waitForTimeout(800);await shot('2sentence')
await p.locator('.panel .chip').first().click();await p.locator('.panel .result').waitFor();console.log('X tr',await p.locator('.panel .result').innerText());await shot('3tr')
await p.goBack();await p.waitForTimeout(300);await p.goBack();await p.waitForTimeout(500)
await add('test/parity/samples/epub3_sigil.epub');await shot('4epub')
await p.touchscreen.tap(200,400);await p.waitForTimeout(500);await p.locator('.reader-bar .ib').nth(3).click();await p.waitForTimeout(500);await shot('5display')
console.log('X voices',await p.evaluate(()=>typeof speechSynthesis))
}catch(e){console.log('X FAIL',e.message);await shot('fail')}
await b.close();await server.close()
