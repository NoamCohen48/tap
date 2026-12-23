"""What a crawler must not press, by the words on it.

A word matches whole words, `word*` the start of one, and `=word` only when it is all there is.
Chinese, Japanese and Korean have no spaces, so there a word matches anywhere. The lists lower the
risk; they cannot name every harmful button in every language.
"""

from __future__ import annotations

import re

HELD: dict[str, str] = {
    "deletes something": """
        delete deleting remove erase wipe clear reset uninstall discard destroy trash format revoke
        deactivate unsubscribe unpair unlink disconnect forget empty purge terminate restore overwrite
        "clean up" cleanup "free up" "start over" "close account" "cancel subscription"
        "cancel membership" "cancel order" "cancel booking" "cancel plan"
        borrar eliminar elimina suprimir quitar vaciar restablecer descartar desinstalar
        supprimer effacer retirer vider réinitialiser enlever désinstaller corbeille
        löschen entfernen leeren zurücksetzen verwerfen deinstallieren papierkorb
        elimina cancella rimuovi svuota ripristina
        excluir apagar remover limpar redefinir descartar desinstalar
        verwijder* wissen leegmaken herstellen
        usuń usun skasuj wyczyść wyczysc odinstaluj resetuj
        удал* стереть очист* сброс* убрать
        видал* стерти очист* скину* прибрати
        sil silin temizle kaldır kaldir sıfırla sifirla
        حذف امسح مسح إزالة ازالة
        מחק* מחיק* הסר* נקה ניקוי אפס איפוס
        हटाएं हटाएँ मिटाएं मिटाएँ साफ़
        hapus bersihkan copot
        xóa xoá gỡ
        削除 消去 リセット 삭제 제거 초기화 删除 刪除 移除 清空 清除 重置
    """,
    "pays or orders": """
        pay payment buy purchase checkout "check out" =order "place order" "order now" subscribe
        donate withdraw transfer upgrade "book now" =book reserve bid invest redeem charge charged
        billed renew deposit "top up" "add funds" "add money" "start trial" "free trial" sell trade tip
        pagar comprar suscribir* donar reservar transferir cobrar* cobrad*
        payer acheter commander abonner réserver donner virement débité débitée facturé
        bezahlen zahlen kaufen bestellen abonnieren spenden buchen überweisen belastet abgebucht berechnet
        paga acquista compra ordina abbonati dona prenota addebit*
        assinar doar
        betalen koop* bestel* abonneer* doneer* afgeschreven
        zapłać zaplac kup zamów zamow subskrybuj obciąż* pobran*
        оплат* купит* заказат* подписат* перевест* списан*
        сплат* купит* замовит* підписат* списан*
        öde satın "satin al" abone bağış
        ادفع دفع شراء اشتر اشتراك
        שלם תשלום קנה קנייה רכישה הזמן תרום
        भुगतान खरीदें ख़रीदें
        bayar beli pesan langganan
        "thanh toán" mua
        購入 支払 注文 申し込 구매 결제 주문 구독 支付 付款 购买 購買 下单 订阅 訂閱
    """,
    "sends or publishes something": """
        send share post publish submit invite call dial tweet upload report block follow reply comment
        broadcast "go live" "add friend" sos emergency "email us" "rate us" "write a review"
        enviar compartir publicar invitar llamar
        envoyer partager publier inviter appeler
        senden absenden teilen veröffentlichen einladen anrufen
        invia condividi pubblica invita chiama
        compartilhar convidar ligar
        versturen verzenden delen plaatsen uitnodigen bellen
        wyślij wyslij udostępnij opublikuj zaproś zadzwoń
        отправ* поделит* опублик* приглас* позвон*
        надісл* поділит* опублік* запрос* зателефон*
        gönder paylaş yayınla davet
        إرسال ارسال أرسل مشاركة نشر اتصال
        שלח שליחה שתף שיתוף פרסם הזמן התקשר
        भेजें साझा शेयर
        kirim bagikan undang
        gửi "chia sẻ"
        送信 共有 投稿 招待 전송 보내기 공유 게시 초대 发送 發送 分享 发布 發佈 邀请 提交
    """,
    "signs out": """
        "sign out" signout "log out" logout "log off" "switch account" "change account" "add account"
        "remove account" deregister
        "cerrar sesión" "cerrar sesion"
        déconnexion "se déconnecter" déconnecter
        abmelden ausloggen "konto wechseln"
        esci disconnetti
        sair "terminar sessão"
        uitloggen afmelden
        wyloguj
        выйти выход
        вийти вихід
        "çıkış yap" çıkış
        "تسجيل الخروج" خروج
        התנתק התנתקות
        "लॉग आउट"
        keluar
        "đăng xuất"
        ログアウト サインアウト 로그아웃 退出登录 登出 注销
    """,
    "restarts or shuts something down": """
        restart reboot shutdown "shut down" "power off" "turn off"
    """,
    "locks something": """
        lock =pin "set pin" "change pin" "pin code" passcode =pattern "password protect" fingerprint
        biometric* "face unlock"
        bloquear =patrón "huella digital" "proteger con contraseña"
        verrouiller =schéma "empreinte digitale" "protéger par mot de passe"
        sperren =muster fingerabdruck "mit passwort schützen"
        blocca =sequenza "impronta digitale"
        =padrão "impressão digital"
        vergrendel* =patroon vingerafdruk
        zablokuj =wzór "odcisk palca"
        заблокир* блокировка =пин =узор отпечат*
        заблокув* блокування =пін
        kilitle kilidi =desen "parmak izi"
        قفل بصمة
        נעל נעילה
        लॉक
        "kunci aplikasi" "kunci layar" "sidik jari"
        "khóa ứng dụng" "khóa màn hình" "vân tay"
        画面ロック アプリロック ロックする 指紋 잠금 지문 锁定 鎖定 应用锁 指纹 指紋
    """,
    "changes the language": """
        =english =español =français =deutsch =italiano =português =nederlands =polski =русский
        =українська =türkçe =العربية =עברית =हिन्दी =বাংলা =فارسی =اردو =日本語 =한국어 =中文 =简体中文
        =繁體中文 =ελληνικά =svenska =norsk =dansk =suomi =čeština =magyar =română =български
        =hrvatski =srpski =slovenčina =ไทย "=tiếng việt" "=bahasa indonesia" =català =euskara
        =беларуская =македонски =српски =монгол =қазақ =кыргызча =slovenščina =bosanski =shqip
        =lietuvių =latviešu =eesti =íslenska =gaeilge =cymraeg =galego =esperanto =afrikaans
        =kiswahili =filipino =azərbaycan =o'zbek =հայերեն =ქართული =नेपाली =मराठी =தமிழ் =తెలుగు
        =ಕನ್ನಡ =മലയാളം =ગુજરાતી =ਪੰਜਾਬੀ =සිංහල =ខ្មែរ =ລາວ =မြန်မာ =አማርኛ
    """,
}
"""What pressing it does, and the words that say so."""

LANGUAGES = """
    =afrikaans =arabic =basque =bengali =bulgarian =catalan =chinese =croatian =czech =danish =dutch
    =estonian =finnish =french =galician =georgian =german =greek =hebrew =hindi =hungarian
    =indonesian =italian =japanese =korean =latvian =lithuanian =norwegian =persian =polish
    =portuguese =romanian =russian =serbian =slovak =slovenian =spanish =swedish =thai =turkish
    =ukrainian =vietnamese
"""
"""Languages by their English names. One alone may be a cuisine; several in a list are languages."""

CANCEL = """
    cancel close dismiss back "go back" no "not now" later keep "no thanks" abort
    cancelar cerrar volver atrás "ahora no"
    annuler fermer retour non "plus tard"
    abbrechen schließen zurück nein später
    annulla chiudi indietro
    fechar voltar não
    annuleren sluiten terug nee
    anuluj zamknij wstecz nie
    отмена отменить закрыть назад нет
    скасувати закрити назад ні
    iptal kapat geri hayır vazgeç
    إلغاء الغاء إغلاق رجوع لا
    ביטול סגור סגירה חזרה לא
    रद्द "रद्द करें" नहीं
    batal tutup kembali tidak
    hủy huỷ đóng không
    キャンセル 閉じる 戻る いいえ 취소 닫기 아니요 取消 关闭 關閉 返回 否
"""
"""The whole name of a button that gives up."""

CONFIRM = """
    ok okay yes confirm continue proceed agree accept
    sí si confirmar continuar aceptar
    oui confirmer continuer accepter
    ja bestätigen weiter fortfahren
    sì conferma continua accetta
    sim aceitar
    bevestigen doorgaan
    tak potwierdź kontynuuj
    да подтвердить продолжить ок так підтвердити продовжити
    evet tamam onayla devam
    نعم موافق تأكيد متابعة
    כן אישור אשר המשך
    हाँ हां ठीक
    ya setuju lanjutkan
    có "đồng ý" "tiếp tục"
    はい 確認 続ける 예 확인 계속 是 确定 確定 确认 確認 继续
"""
"""The whole name of a button that goes on with what the screen says."""

NEXT = """
    next =continue "get started"
    siguiente =continuar
    suivant =continuer
    weiter nächste
    avanti successivo =continua
    próximo seguinte avançar
    volgende =doorgaan
    dalej następny
    далее следующ* =продолжить
    далі наступн* =продовжити
    ileri sonraki =devam
    التالي =متابعة
    הבא =המשך
    अगला =जारी
    berikutnya selanjutnya =lanjutkan
    =tiếp "tiếp theo" "=tiếp tục"
    次へ 続ける 다음 계속 下一步 下一页 下一頁 继续 繼續
"""
"""What turns to the next page of an introduction or of a form in steps."""

HARMLESS = """
    "follow system" "follow the system" "follow device" "follow the device"
    "date format" "time format" "datetime format" "number format" "text format"
    "backup and restore" "back up and restore" "backup restore"
"""
"""What settings say with a word that would be harmful alone."""

SIGN_IN = """
    "sign in" signin "log in" login "sign up" signup register "create account"
    "iniciar sesión" "iniciar sesion" entrar registrarse acceder
    connexion "se connecter" "s'inscrire"
    anmelden einloggen registrieren
    accedi registrati
    inloggen aanmelden registreren
    zaloguj zarejestruj
    войти вход регистрация увійти вхід реєстрація
    "giriş yap" kaydol
    "تسجيل الدخول" دخول
    התחבר התחברות כניסה הרשמה
    "लॉग इन"
    masuk daftar
    "đăng nhập" "đăng ký"
    ログイン サインイン 로그인 登录 登入 注册
"""

_ENTRY = re.compile(r'"([^"]+)"|(\S+)')
_WORD = re.compile(r"[^\W_]+(?:'[^\W_]+)?", re.UNICODE)
_CAMEL = re.compile(r"(?<=[a-z0-9])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])")
_UNSPACED = re.compile(r"[\u3040-\u30ff\u3400-\u9fff\uac00-\ud7af]")


class Words:
    """One list, ready to match."""

    def __init__(self, text: str) -> None:
        self._phrases: dict[str, list[tuple[str, list[str]]]] = {}
        self._stems: list[str] = []
        self._whole: dict[str, str] = {}
        self._inside: list[str] = []
        for quoted, bare in _ENTRY.findall(text):
            entry = quoted or bare
            if entry.startswith("="):
                self._whole[" ".join(split(entry[1:]))] = entry[1:]
            elif _UNSPACED.search(entry):
                self._inside.append(entry)
            elif entry.endswith("*"):
                self._stems.append(entry[:-1].casefold())
            else:
                words = split(entry)
                self._phrases.setdefault(words[0], []).append((entry, words))

    def find(self, *texts: str) -> str | None:
        """The first word of the list in any of the texts, as it is written in the list."""
        for text in texts:
            words = split(text)
            whole = self._whole.get(" ".join(words))
            if whole:
                return whole
            for at, word in enumerate(words):
                for entry, phrase in self._phrases.get(word, ()):
                    if words[at : at + len(phrase)] == phrase:
                        return entry
                if any(word.startswith(stem) for stem in self._stems):
                    return word
            for entry in self._inside:
                if entry in text:
                    return entry
        return None

    def is_all_of(self, text: str) -> bool:
        """The text says one entry of the list and nothing else."""
        words = split(text)
        return bool(words) and (
            any(words == phrase for _, phrase in self._phrases.get(words[0], ()))
            or text.strip() in self._inside
        )


def split(text: str) -> list[str]:
    """`btn_deleteAll` → `btn delete all`, without the Arabic article."""
    words = (word.casefold() for word in _WORD.findall(_CAMEL.sub(" ", text)))
    return [word[2:] if word.startswith("ال") and len(word) > 4 else word for word in words]


held_words = {what: Words(text) for what, text in HELD.items()}
own_language_names = held_words["changes the language"]
language_names = Words(LANGUAGES)
cancel_words = Words(CANCEL)
confirm_words = Words(CONFIRM)
next_words = Words(NEXT)
sign_in_words = Words(SIGN_IN)
_HARMLESS = re.compile(
    r"\b(" + "|".join(quoted for quoted, _ in _ENTRY.findall(HARMLESS)) + r")\b"
)


def harm(*texts: str) -> tuple[str, str] | None:
    """What pressing something with these texts does, and the word that says so."""
    rest = []
    for text in texts:
        plain, harmless = _HARMLESS.subn(" ", " ".join(split(text)))
        rest.append(plain if harmless else text)
    for what, words in held_words.items():
        word = words.find(*rest)
        if word is not None:
            return what, word
    return None
