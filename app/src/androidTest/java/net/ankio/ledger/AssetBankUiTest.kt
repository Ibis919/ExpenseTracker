package net.ankio.ledger

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.core.app.ApplicationProvider
import androidx.lifecycle.Lifecycle
import net.ankio.ledger.ui.MainActivity
import net.ankio.ledger.core.*
import net.ankio.ledger.data.LedgerRecord
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AssetBankUiTest {
    @Test fun blankNameAndMissingBalanceExplainTheirRequiredFields() {
        val app=ApplicationProvider.getApplicationContext<LedgerApp>();val before=app.store.accounts().map { it.id }.toSet()
        try { ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val ui=WebUiProbe(scenario);ui.ready();ui.run("go('assets');document.querySelector('#add-account').click();document.querySelector('#account-kind').value='wechat';document.querySelector('#account-kind').dispatchEvent(new Event('change'));document.querySelector('#account-name').value='';document.querySelector('#account-amount').value='';document.querySelector('#account-form').requestSubmit()")
            ui.await("document.querySelector('#account-name').getAttribute('aria-invalid')==='true'")
            assertEquals("请输入账户名称",ui.text("document.querySelector('#account-name-error').textContent"))
            ui.run("document.querySelector('#account-name').value='微信';document.querySelector('#account-form').requestSubmit()")
            ui.await("document.querySelector('#account-amount').getAttribute('aria-invalid')==='true'")
            assertEquals("请输入余额，可填 0",ui.text("document.querySelector('#account-amount-error').textContent"))
            ui.run("document.querySelector('#account-amount').value='0';document.querySelector('#account-form').requestSubmit()")
            ui.await("!document.querySelector('#sheet').open")
            val saved=app.store.accounts().last { it.kind=="wechat" && it.amountCents==0L }
            assertEquals("微信",saved.name)
            for ((kind,name) in listOf("cash" to "现金", "custom" to "自定义")) {
                ui.run("editAccount();document.querySelector('[data-account-kind=$kind]').click();document.querySelector('#account-amount').value='oops';document.querySelector('#account-form').requestSubmit()")
                ui.await("document.querySelector('#account-amount').getAttribute('aria-invalid')==='true'")
                assertEquals(before.size + if (kind=="cash") 1 else 2,app.store.accounts().size)
                ui.run("document.querySelector('#account-amount').value='12.34';document.querySelector('#account-form').requestSubmit()")
                ui.await("!document.querySelector('#sheet').open")
                assertEquals(name,app.store.accounts().last { it.kind==kind && it.id !in before }.name)
            }
        } } finally {app.store.accounts().filter { it.id !in before }.forEach { app.store.deleteAccount(it.id) };app.changed()}
    }
    @Test fun pausedActivityDoesNotRebuildInvisibleLedgerOnRevision() {
        val app=ApplicationProvider.getApplicationContext<LedgerApp>()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val web=WebUiProbe(scenario);web.ready()
            web.run("window.__backgroundRefreshes=0;window.__originalLedgerEvent=LedgerUI.event;LedgerUI.event=function(type,data){if(type==='refresh')window.__backgroundRefreshes++;return window.__originalLedgerEvent(type,data)}")
            var activity:MainActivity?=null
            scenario.onActivity { activity=it }
            scenario.moveToState(Lifecycle.State.CREATED)
            val latch=java.util.concurrent.CountDownLatch(1)
            var count=""
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().runOnMainSync {
                activity!!.webView.evaluateJavascript("window.__backgroundRefreshes=0",null)
            }
            app.changed();android.os.SystemClock.sleep(300)
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().runOnMainSync {
                activity!!.webView.evaluateJavascript("window.__backgroundRefreshes") { count=it;latch.countDown() }
            }
            assertTrue(latch.await(5,java.util.concurrent.TimeUnit.SECONDS))
            assertEquals("0",count)
            scenario.moveToState(Lifecycle.State.RESUMED)
            web.await("window.__backgroundRefreshes>0")
        }
    }

    @Test fun historicalAccountUsesGenericIconAndSavingDoesNotRewriteKindOrBalance() {
        val app=ApplicationProvider.getApplicationContext<LedgerApp>()
        val old=app.store.saveAccount(net.ankio.ledger.data.LedgerAccount(name="旧账合成账户",kind="bank_bocom",amountCents=12345))
        try { ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val web=WebUiProbe(scenario);web.ready();web.run("go('assets');editAccount(${old.id})")
            web.await("document.querySelector('[data-account-kind=custom]').classList.contains('selected')")
            assertEquals("true",web.value("document.getElementById('account-bank')===null"))
            web.run("document.getElementById('account-form').requestSubmit()")
            web.await("!document.getElementById('sheet').open")
            assertEquals(old.kind,app.store.getAccount(old.id)!!.kind)
            assertEquals(12345L,app.store.getAccount(old.id)!!.amountCents)
        } } finally { app.store.deleteAccount(old.id);app.changed() }
    }

    @Test fun walletChoicesPreserveCustomNameAndHaveNoBankSetup() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val web=WebUiProbe(scenario);web.ready();web.run("go('assets');editAccount()")
            assertEquals("wechat,alipay,cash,custom",web.text("Array.from(document.querySelectorAll('[data-account-kind]'),e=>e.dataset.accountKind).join(',')"))
            web.run("document.querySelector('#account-name').value='饭卡';document.querySelector('[data-account-kind=cash]').click()")
            assertEquals("饭卡",web.text("document.querySelector('#account-name').value"))
            assertEquals("true",web.value("document.querySelector('#account-bank-field')===null"))
        }
    }

    @Test fun directionPrecedesCurrencyInEditorAndLedger() {
        val app=ApplicationProvider.getApplicationContext<LedgerApp>()
        val now=System.currentTimeMillis()
        val record=app.store.saveEdited(LedgerRecord(capture=Capture(Source.MANUAL,"manual","",now),
            bill=ParsedBill(2250,Direction.EXPENSE,"符号测试057","餐饮",now,null,true,"",true),state=RecordState.POSTED))
        try { ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val web=WebUiProbe(scenario);web.ready();web.run("newDraft();updateAmountSign()")
            assertEquals("− ¥",web.text("document.querySelector('#amount-sign').textContent"))
            web.run("go('ledger');query='符号测试057';month=localMonth(Date.now());filter='expense';viewKey='';refresh()")
            assertEquals("− ¥ 22.5",web.text("document.querySelector('.entry-amount').textContent"))
            web.run("showCategoryDetails('餐饮','expense')")
            assertEquals("− ¥ 22.5",web.text("document.querySelector('[data-category-record=\"${record.id}\"] strong').textContent"))
            app.store.saveEdited(record.copy(bill=record.bill.copy(direction=Direction.INCOME)));app.changed()
            web.run("closeSheet();filter='income';viewKey='';refresh()")
            assertEquals("+ ¥ 22.5",web.text("document.querySelector('.entry-amount').textContent"))
        } } finally { app.store.delete(record.id);app.changed() }
    }
}
