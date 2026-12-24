package io.github.anki5widget.data

/**
 * 50 100%-original seed vocabulary entries calibrated for CET-6 (~450) learners:
 * excludes elementary CET-4/high-school words and archaic academic words,
 * focusing on practical, high-frequency spoken & written workplace/daily expressions.
 */
object StarterVocabulary {
    const val STARTER_DECK_NAME = "CET6+ 日常实用进阶词库"

    data class SeedWord(
        val word: String,
        val phonetic: String,
        val pos: String,
        val meaning: String,
        val exampleEn: String,
        val exampleZh: String,
    )

    val entries: List<SeedWord> = listOf(
        SeedWord("pragmatic", "/præɡˈmætɪk/", "adj.", "务实的，讲求实效的", "We need a pragmatic solution that fits our current budget.", "我们需要一个符合当前预算的务实方案。"),
        SeedWord("resilient", "/rɪˈzɪliənt/", "adj.", "有韧性的，能迅速恢复的", "Small local shops proved surprisingly resilient after the downturn.", "当地小店在低迷期后展现出了惊人的恢复力。"),
        SeedWord("ambiguous", "/æmˈbɪɡjuəs/", "adj.", "含糊不清的，模棱两可的", "His reply was too ambiguous for us to make a final call.", "他的回复太含糊，我们没法做最终决定。"),
        SeedWord("alleviate", "/əˈliːvieɪt/", "v.", "缓解，减轻（压力、痛楚或问题）", "Stretching every hour helps alleviate lower back stiffness.", "每小时拉伸一下有助于缓解下背部僵硬。"),
        SeedWord("mitigate", "/ˈmɪtɪɡeɪt/", "v.", "降低，缓和（风险或负面影响）", "Backing up files daily will mitigate the impact of hardware failure.", "每天备份文件能降低硬件故障带来的损失。"),
        SeedWord("nuance", "/ˈnjuːɑːns/", "n.", "细微差别，微妙之处", "Automated subtitles often miss the nuance of casual humor.", "自动字幕常常捕捉不到日常幽默里的微妙语气。"),
        SeedWord("obsolete", "/ˌɒbsəˈliːt/", "adj.", "过时的，已被淘汰的", "That charging cable became obsolete once all devices switched ports.", "所有设备换接口后，那种充电线就被淘汰了。"),
        SeedWord("plausible", "/ˈplɔːzəbl/", "adj.", "看似合理的，说得通的", "Her explanation for missing the train sounded plausible enough.", "她对错过火车给出的解释听起来挺说得通。"),
        SeedWord("redundant", "/rɪˈdʌndənt/", "adj.", "多余的，重复累赘的", "You can delete the last paragraph since it feels redundant.", "最后一段显得有些重复多余，你可以删掉。"),
        SeedWord("scrutinize", "/ˈskruːtənaɪz/", "v.", "仔细核查，审视", "Always scrutinize the rental contract before signing your name.", "签字之前一定要仔细核查租房合同。"),
        SeedWord("tangible", "/ˈtændʒəbl/", "adj.", "看得见摸得着的，实实在在的", "After three months of workouts, she finally saw tangible results.", "坚持锻炼三个月后，她终于看到了实实在在的效果。"),
        SeedWord("versatile", "/ˈvɜːsətaɪl/", "adj.", "用途广泛的，多面手的", "A light waterproof jacket is super versatile for spring travel.", "一件轻便防水外套在春游时非常百搭实用。"),
        SeedWord("viable", "/ˈvaɪəbl/", "adj.", "切实可行的，能跑通的", "Working remotely twice a week is a viable option for our team.", "每周远程办公两天对我们团队来说是个可行方案。"),
        SeedWord("candid", "/ˈkændɪd/", "adj.", "坦率的，直言不讳的", "I appreciate your candid feedback on my draft slides.", "很感谢你对我的演示文稿初稿给出坦率意见。"),
        SeedWord("complacent", "/kəmˈpleɪsnt/", "adj.", "自满松懈的，掉以轻心的", "Early success shouldn't make us complacent about product quality.", "初期的顺利不能让我们对产品质量掉以轻心。"),
        SeedWord("concise", "/kənˈsaɪs/", "adj.", "简明扼要的，精炼的", "Keep your status update concise so the meeting finishes on time.", "进度汇报请尽量简明扼要，方便会议准时结束。"),
        SeedWord("detrimental", "/ˌdetrɪˈmentl/", "adj.", "有害的，产生不利影响的", "Staying up scrolling late is detrimental to deep sleep.", "熬夜刷手机对深度睡眠非常不利。"),
        SeedWord("discrepancy", "/dɪˈskrepənsi/", "n.", "出入，不一致，差额", "The accountant spotted a minor discrepancy between the two receipts.", "会计发现这两张单据之间有一点小出入。"),
        SeedWord("feasible", "/ˈfiːzəbl/", "adj.", "行得通的，做得到的", "Launching by Friday isn't feasible unless we cut two minor features.", "除非砍掉两个次要功能，否则周五上线不太现实。"),
        SeedWord("leverage", "/ˈliːvərɪdʒ/", "v./n.", "充分利用，借助（现有优势）", "You can leverage your bilingual skills when applying for that role.", "申请那个岗位时，你可以充分发挥自己的双语优势。"),
        SeedWord("negligible", "/ˈneɡlɪdʒəbl/", "adj.", "微不足道的，可忽略不计的", "The battery drain from this home widget is almost negligible.", "这个桌面小组件的耗电量几乎可以忽略不计。"),
        SeedWord("tentative", "/ˈtentətɪv/", "adj.", "暂定的，初步试探的", "Let's set a tentative meeting for Thursday afternoon first.", "咱们先把会议暂定在周四下午吧。"),
        SeedWord("unanimous", "/juˈnænɪməs/", "adj.", "全体一致同意的", "The group reached a unanimous decision to postpone the trip.", "大家一致同意把这次出行往后推迟。"),
        SeedWord("bottleneck", "/ˈbɒtlnek/", "n.", "瓶颈，卡壳的环节", "Slow review approval has become the main bottleneck in our workflow.", "审批太慢已经成了我们流程里的最大卡点。"),
        SeedWord("streamline", "/ˈstriːmlaɪn/", "v.", "精简，使（流程）更顺畅高效", "We streamlined the onboarding steps from ten pages down to two.", "我们把新手引导流程从十页精简到了两页。"),
        SeedWord("backfire", "/ˌbækˈfaɪə(r)/", "v.", "适得其反，弄巧成拙", "Hiding bad news from clients will eventually backfire.", "向客户隐瞒坏消息早晚会弄巧成拙。"),
        SeedWord("downplay", "/ˌdaʊnˈpleɪ/", "v.", "淡化，轻描淡写", "He tried to downplay the injury so nobody would worry.", "他故意淡化伤情，免得大家担心。"),
        SeedWord("overhaul", "/ˈəʊvəhɔːl/", "v./n.", "彻底改造，全面大修", "They plan to overhaul the outdated booking system next quarter.", "他们打算下季度对老旧的预约系统做一次彻底改造。"),
        SeedWord("stalemate", "/ˈsteɪlmeɪt/", "n.", "僵局，相持不下的局面", "Salary talks ended in a stalemate after two hours.", "薪资谈判聊了两个小时还是陷入了僵局。"),
        SeedWord("skeptical", "/ˈskeptɪkl/", "adj.", "持怀疑态度的，不太相信的", "I was skeptical at first, but the new workflow really saves time.", "起初我还有点怀疑，但新流程确实省时间。"),
        SeedWord("erratic", "/ɪˈrætɪk/", "adj.", "忽好忽坏的，不稳定的", "The café's Wi-Fi has been erratic all afternoon.", "咖啡馆的无线网整个下午都时断时续。"),
        SeedWord("tedious", "/ˈtiːdiəs/", "adj.", "繁琐乏味的，冗长单调的", "Renaming hundreds of photos by hand is a tedious chore.", "手动重命名几百张照片真是件繁琐枯燥的活儿。"),
        SeedWord("lucrative", "/ˈluːkrətɪv/", "adj.", "利润丰厚的，赚钱的", "Repairing vintage cameras turned into a surprisingly lucrative side gig.", "修理老相机意外变成了一份收入相当可观的副业。"),
        SeedWord("procrastinate", "/prəˈkræstɪneɪt/", "v.", "拖延，耽搁", "Whenever a task feels vague, I tend to procrastinate.", "一碰到目标模糊的任务，我就容易拖延。"),
        SeedWord("jeopardize", "/ˈdʒepədaɪz/", "v.", "危及，损害（机会、关系或安全）", "One careless leak could jeopardize months of negotiation.", "一次大意的泄密就可能毁掉好几个月的谈判成果。"),
        SeedWord("fluctuate", "/ˈflʌktʃueɪt/", "v.", "上下波动，起伏不定", "Airfare prices fluctuate wildly during the holiday week.", "假期那周机票价格上下波动得特别厉害。"),
        SeedWord("reconcile", "/ˈrekənsaɪl/", "v.", "调和，使一致；和解", "It is hard to reconcile a tight deadline with zero overtime.", "既要工期极紧又要零加班，这两件事很难兼顾。"),
        SeedWord("spontaneous", "/spɒnˈteɪniəs/", "adj.", "临时起意的，自然流露的", "Some of our best road trips were completely spontaneous.", "我们最开心的一些自驾游全都是临时起意出发的。"),
        SeedWord("arbitrary", "/ˈɑːbɪtrəri/", "adj.", "随意的，武断拍脑袋的", "The five-hundred-word limit felt arbitrary rather than helpful.", "五百字的字数限制让人觉得是拍脑袋定的，没啥实际意义。"),
        SeedWord("mandatory", "/ˈmændətəri/", "adj.", "强制性的，必须参加的", "Wearing a helmet is mandatory on this cycling trail.", "在这条骑行道上必须佩戴头盔。"),
        SeedWord("reckless", "/ˈrekləs/", "adj.", "鲁莽的，不计后果的", "Making reckless bets with borrowed money never ends well.", "拿借来的钱去鲁莽押注从来不会有好结果。"),
        SeedWord("cynical", "/ˈsɪnɪkl/", "adj.", "愤世嫉俗的，冷嘲怀疑的", "Years of false ads made consumers cynical about miracle claims.", "多年的虚假宣传让消费者对各种神奇功效充满了怀疑。"),
        SeedWord("stagnant", "/ˈstæɡnənt/", "adj.", "停滞不前的，毫无起色的", "Sales remained stagnant until they redesigned the packaging.", "在他们重新设计包装之前，销量一直停滞不前。"),
        SeedWord("unprecedented", "/ʌnˈpresɪdentɪd/", "adj.", "前所未有的，空前的", "The indie documentary drew unprecedented attention online.", "那部独立纪录片在网上引发了前所未有的关注。"),
        SeedWord("benchmark", "/ˈbentʃmɑːk/", "n./v.", "基准，参照标杆", "We tested three tablets to set a clear battery benchmark.", "我们实测了三台平板，以此建立清晰的续航参照标准。"),
        SeedWord("trade-off", "/ˈtreɪd ɒf/", "n.", "权衡，取舍交换", "Choosing a lighter laptop usually involves a trade-off in port variety.", "选更轻薄的笔记本，通常要在接口丰富度上做些取舍。"),
        SeedWord("caveat", "/ˈkæviæt/", "n.", "前提提醒，附带需要注意的限制", "The plan works well, with one caveat: everyone must update tonight.", "这方案很管用，但有个前提提醒：今晚大家都得完成更新。"),
        SeedWord("rapport", "/ræˈpɔː(r)/", "n.", "融洽默契的关系", "She quickly built a warm rapport with the new interns.", "她很快就和新来的实习生们建立起了融洽的关系。"),
        SeedWord("endorse", "/ɪnˈdɔːs/", "v.", "公开支持，赞同，背书", "Most engineers on the team endorse switching to the simpler tool.", "团队里大多数工程师都赞成换成那个更简洁的工具。"),
        SeedWord("address", "/əˈdres/", "v.", "（熟词僻义）着手解决，正式处理", "We should address the root cause instead of patching symptoms.", "我们应该着手解决根本原因，而不是只给表象打补丁。"),
    )

    fun toPreviewCards(limit: Int = 50): List<WordCard> =
        entries.take(limit).mapIndexed { idx, e ->
            WordCard(
                noteId = (idx + 1L),
                cardOrd = 0,
                word = e.word,
                phonetic = e.phonetic,
                pos = e.pos,
                meaning = "${e.pos} ${e.meaning}".trim(),
                exampleEn = e.exampleEn,
                exampleZh = e.exampleZh,
                isPreview = true,
            )
        }
}
