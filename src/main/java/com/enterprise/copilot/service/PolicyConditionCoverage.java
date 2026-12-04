package com.enterprise.copilot.service;

import com.enterprise.copilot.service.PolicyEvidenceCheck.Condition;

import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** Binds an explicit policy decision to the requested action, object, and business context. */
final class PolicyConditionCoverage {
    private static final String SEGMENT = "[^。;?!，,\\r\\n]{0,14}";
    private static final String CLAIM_GAP =
            "(?:(?!是否|能否|可否|会不会)[^。;?!，,\\r\\n]){0,18}";
    private static final String DECISION =
            "(?<!是否)(?<!能否)(?<!可否)(?:允许|支持|禁止|不得|不可|不能|不予|不允许|仅限|只限|只能|不能够"
                    + "|(?:可(?:以)?)(?!能)|必须|务必|请(?:先|勿|不要)|应当|应先|应|需要|须|需|无需|不用|不必|会|不会|将)";
    private static final Pattern QUESTION = Pattern.compile(
            "吗\\s*$|么\\s*$|是否|能否|可否|有没有|有无|能不能|可不可以|允不允许|会不会|还是|要不要"
                    + "|有(?:无|没有)?(?:明文)?(?:规定|要求|写明)|(?:谁|哪一方)(?:来|负责|应当)?(?:送达|通知|签收)"
                    + "|多久|多长时间|什么时候|什么(?:规定|条件|要求)|哪些(?:规定|条件|要求)|如何|怎么"
                    + "|(?:多少|几)(?:个)?(?:工作日|自然日|天|日|周|月|年|小时)"
                    + "|(?:哪(?:一)?种|哪类|何种)(?:书面(?:证明|凭证)|联系人|收件人)|按什么(?:顺序|优先级)"
                    + "|(?:填写?|写|提交|提供)(?:什么|哪些)|哪个(?:字段|号码)");
    private static final String RENEWAL = "续费|续订|续约";
    private static final String TRAFFIC = "流量|用量";
    private static final String VENDOR_TRAFFIC =
            "(?:厂商|供应商|服务商|平台|系统)(?:侧|服务)?(?:异常|故障|触发|产生|引起|导致)|异常(?:流量|请求)";
    private static final String ACCOUNTING_EXCLUSION =
            "(?:扣除|扣掉|剔除|排除|不计入|不统计|不扣除|照常计入|仍(?:然)?计入)|(?:不算|另算|单独计算)";
    private static final String DATA = "数据|(?:客户|用户|本地|设备|磁盘|硬盘|已有)(?:的)?(?:文件|配置)|磁盘|硬盘";
    private static final String SPEED_TEST = "测速|(?:带宽|速率)(?:达标)?(?:核验|复核|测试)";
    private static final String QUIET_NETWORK =
            "(?:停止|关掉|关闭|停掉|暂停|清空|隔离)[^。;?!，,\\r\\n]{0,9}(?:流量|传输|下载|业务)|停流|空载";
    private static final String WAIT = "等待|间隔|静置|等(?=多久|多长|多少|至少|不少于|\\s*\\d)";
    private static final String WAIT_LIMIT =
            "(?:\\d+(?:\\.\\d+)?|[零一二两三四五六七八九十百半]+)\\s*(?:个)?(?:秒(?:钟)?|分(?:钟)?|小时)";
    private static final String NO_WAIT = "无需等待|无须等待|不用等待|(?:可|可以|允许)立即(?:开始|测速|测试)";
    private static final String MANUAL_RENEWAL = "(?:手动|手工|自行|自己)续(?:费|订|约)";
    private static final String CLOCK_POINT =
            "(?:\\d{1,2}:[0-5]\\d|(?:\\d{1,2}|[零〇一二两三四五六七八九十]{1,3})(?:点|时)(?:[0-5]?\\d分)?)";
    private static final String CLOCK_CUTOFF =
            CLOCK_POINT + "(?:之前|以前|前|为止|截止)|(?:截止(?:至|到)?|最晚|最迟|截至|不晚于)"
                    + "[^。;?!，,\\r\\n]{0,10}" + CLOCK_POINT;
    private static final String COMPLAINT = "投诉|申诉|COMPLAINT";
    private static final String MERGE_REQUEST = "合并|并单|归并|合成一(?:张|个|单)|(?:重复|两张|多张|多笔)"
            + "[^。;?!，,\\r\\n]{0,10}分别(?:受理|处理|核实)|(?:分别|分开)(?:受理|处理)(?:投诉|工单)";
    private static final String MERGING_TICKETS =
            "(?:合并|归并)(?:为一(?:张|个|单)|处理|受理|(?:[这此几两多]张)?(?:投诉)?工单|(?=[。;?!，,\\r\\n]|$))"
                    + "|并单|合成一(?:张|个|单)|(?:工单|投诉)(?:必须|须|应当|应)(?:分别|分开)(?:受理|处理)";
    private static final String GIFT = "赠品|赠送品|随单礼品";
    private static final String PACKAGE_STATE =
            "原封|未(?:启|拆|开)封|拆封|开封|拆过|开过|外包装|包装(?:状态|完好|完整)";
    private static final String GIFT_PRESERVATION = "(?:" + GIFT + ")(?:的包装)?\\s*(?:" + DECISION
            + ")\\s*(?:保持|保留|处于|维持|要求|满足)?\\s*(?:原封|未(?:启|拆|开)封|包装(?:完好|完整)|外包装完好)"
            + "|(?:" + GIFT + ")(?:已|若|如|已经)?(?:拆封|开封|拆过|开过)[^。;?!，,\\r\\n]{0,10}"
            + "(?:不影响|可(?:以)?|不得|会导致|不支持)(?:整套)?退货";
    private static final String WITHDRAW = "撤回|撤销|撤掉|撤单|撤去|撤下|取消";
    private static final String REFUND_TICKET = "(?:退款|退费)(?:工单|申请|单)";
    private static final String TICKET_DETERMINER = "(?:(?:这|那|该|此)(?:张|笔|个)?|已(?:经)?(?:提交|登记|受理|发起)的?){0,2}";
    private static final String REVIEW_STAGE = "(?:(?:尚未|还没|没有|没|未经|未)(?:审核|处理|受理)(?:完|通过)?"
            + "(?:前|时)?|(?:审核|受理|处理)(?:前|期间|中))?";
    private static final String SIGNER = "本人亲签|亲自签(?:字|署|名)?|本人签(?:字|署|名)?|代签|代为签署|签署人|签字人";
    private static final String MIGRATION_RESOURCE = "(?:预留|机房|目标(?:机房)?)(?:的)?(?:这批|那批|已预留的)?资源"
            + "|资源预留|资源名额|预留名额";
    private static final String PARTS = "部件|零部件|配件|备件|零件";
    private static final String BUY_PARTS = "单买|零购|单购|单独(?:购买|采购)|自行(?:购买|采购)|购买|采购";
    private static final String MULTI_LINE = "两(?:条|路|根)线(?:路)?|多(?:条|路)线路|双(?:网口|线路)|同一台(?:电脑|终端)";
    private static final String CONCURRENT_TEST = "同时(?:测|测试|测速)|并行(?:测|测试|测速)|分开(?:测|测试|测速)"
            + "|逐条(?:测|测试|测速)|隔离(?:测|测试|测速)";
    private static final String SHIPPING_RETURN = "退货|退回|退换|寄回";
    private static final String CROSS_ORDER = "不同订单|多订单|多笔订单|两(?:张|笔)订单|跨订单";
    private static final String JOINED_SHIPPING = "合箱|并箱|拼箱|合包|一起装箱|(?:共用|合用|共享)(?:一(?:个|张)|同一(?:个|张)?)?"
            + "(?:快递|寄件|物流)?(?:包装|外箱|运单)|分别(?:包装|寄回|寄件)";
    private static final String INVOICE = "电子发票|电子票据|开票|开具(?:企业抬头的?)?发票|收票|发票抬头";
    private static final String POSTAL_ADDRESS = "收件地址|邮寄地址|快递地址|配送地址|寄送地址";
    private static final String CONTACT_FIELD = "联系(?:方式|字段|信息)|收票邮箱|接收(?:电子)?发票的?邮箱";
    private static final String TAX_FIELD = "纳税人识别号|税号|企业(?:身份)?(?:识别|标识)(?:字段|信息)|企业身份字段";
    private static final String FIELD_QUESTION = "填(?:写)?什么|写什么|填写哪(?:个|项)|哪个字段|提供什么|怎么填|如何填写";
    private static final String ADDRESS_AS_CONTACT = inSentence(POSTAL_ADDRESS,
            localPair("替代|代替|替换|填(?:写)?(?:在|到|入|作|成|进)|作为|当(?:作|成)", CONTACT_FIELD));
    private static final ScopedRequirement INVOICE_CONTACT_SUBSTITUTION = rule(INVOICE, ADDRESS_AS_CONTACT,
            invoiceField("电子邮箱|电子邮件地址|收票邮箱|E-?MAIL"));
    private static final ScopedRequirement REFUND_TICKET_WITHDRAWAL = refundTicketWithdrawal();
    private static final String EXCHANGE_AND_REFUND = inSentence("REFUND|退款|退货", "EXCHANGE|换货|换新|换货单");
    private static final String PARALLEL_APPLICATIONS =
            "(?:同时|并行|一并)(?:登记|提交|发起|保留|办理|存在)|两(?:种|类)(?:申请|工单)(?:并存|并行)|(?:只|仅)(?:能|可)(?:留|保留|提交|登记)一(?:张|种|份)";
    private static final String EXTERNAL_PARTY = "分包商|承包商|施工方|外包(?:方|人员)|第三方|外部(?:机构|人员|合作方)";
    private static final String COMPLAINT_MATERIAL = "投诉附件|附件|原始照片|原始材料|投诉材料|核实材料|投诉记录";
    private static final String MATERIAL_ACCESS = "(?:查看|访(?:问|阅)|查阅|调阅|下载|接收|调取|获取|分享|转交|提供|开放)";
    private static final String CUSTOMER_CONSENT = "(?:客户|用户|投诉人)(?:另行)?(?:授权|同意|许可)|经(?:客户|用户|投诉人)(?:授权|同意)";
    private static final String REFUND_INSTALLMENTS =
            "(?:分(?:多次|次|多笔|笔|批|期)|拆成(?:两|多)笔)(?:原路)?(?:退款|退回|打回|返还|打款|支付)"
                    + "|拆(?:分|开)(?:退款|退费|退回|打款)|(?:一次性|一笔)(?:原路)?(?:退款|退回|打回|返还)"
                    + "|退款(?:必须|只能|仅可)(?:一次性|合为一笔)";
    private static final String NETWORK_ADAPTER = "网卡|网络适配器|网口|以太网接口";
    private static final String ADAPTER_SPEC = "规格|最低|至少|千兆|万兆|\\d+(?:\\.\\d+)?\\s*(?:GBE|GBPS|GBASE|MBPS)";
    private static final String ADAPTER_REQUIREMENT =
            "千兆|万兆|\\d+(?:\\.\\d+)?\\s*(?:GBE|GBPS|GBASE|MBPS)|不(?:限定|要求)(?:速率|规格)|不限(?:速率|规格)";
    private static final String DEVICE_LOG = "事件日志|接入设备(?:的)?日志|原始日志|诊断日志|运行日志|故障日志|排障日志|设备日志";
    private static final String RETENTION = "留存|保留|保存|归档";
    private static final String RETENTION_REQUIREMENT =
            "(?:\\d+(?:\\.\\d+)?|[零一二两三四五六七八九十百半]+)\\s*(?:个)?(?:工作日|自然日|天|日|小时|周|月|年)"
                    + "|无需(?:留存|保留|保存|归档)|不(?:要求|必)(?:留存|保留|保存|归档)|永久(?:留存|保留|保存|归档)";
    private static final String CONVERSION = "汇率|原币|币种折算|外币换算";
    private static final String RATE_REFERENCE = "(?:支付|付款|扣款|交易|入账|结算|核对|对账|退款)(?:当天|当日|日|时|时点)"
            + "|(?:官方|结算银行|付款银行|固定)(?:的)?(?:中间价|牌价|结算汇率|汇率)";
    private static final String SURVEY = "勘察|勘测|现场查勘";
    private static final String SURVEY_CHANGE = "换(?:了|到)?(?:新楼层|楼层|楼栋|地址)|改(?:到|至)(?:同楼)?(?:另一层|其他楼层)"
            + "|(?:新|不同|其他|另一|原)(?:楼层|地址|楼栋|场地)|跨(?:楼层|楼栋)|楼层(?:变化|变更)";
    private static final String SURVEY_REUSE = "沿用|复用|照用|继续使用|直接使用|重新(?:勘察|勘测|查勘)|再次勘察";
    private static final String EMAIL = "邮箱|电子邮件|邮件地址|E-?MAIL";
    private static final String EMAIL_OWNERSHIP =
            "自有域名|企业域名|公司域名|域名归属|企业自有|本企业|公司自己的|受托方|代理(?:记账|机构|人|方)|第三方|外部(?:机构|人员)|代收";
    private static final String DOCUMENT_RESEND = "重发|补发(?:电子发票)?(?:邮件|电子附件)|重新发送|改发|再次发送";
    private static final String DOCUMENT_CONTINUITY = "保留|沿用|不变|照旧|保持原(?:样|值)|变更|更改|重新(?:编号|生成|开具)";
    private static final String SERIAL_MARK = "序列号|机身(?:编号|号码)|箱贴(?:编号|号码)";
    private static final String WRITTEN_PROOF = "书面(?:证明|凭证|说明)|确认函|核实函|证明函|核对报告|(?:序列号|编号)证明";
    private static final String ISSUE_PROOF = "出具|开具|签发|发放|开立|(?:出|开)(?:一份|哪一种|什么)|提供";
    private static final String SEAL = "(?:加)?盖(?:电子)?(?:公)?章|(?:电子)?公章|签章";
    private static final String AUTORENEW_STATE = "自动(?:续订|续费|续约)(?:的)?(?:状态|设置|开关)?";
    private static final String MANUAL_PAYMENT = MANUAL_RENEWAL
            + "|手动续(?:过|了)(?:一轮|一期|一次)?|(?:手动|手工|自行)(?:支付|付|购买)(?:下一期|下期|新一期)";
    private static final String AUTORENEW_CHANGE =
            "重新(?:打开|开启|启用|激活)|自动(?:打开|开启|重开)|恢复(?:开启|启用|自动续订|自动续费)"
                    + "|保持(?:原来|原先|当前)?关闭|继续关闭|维持关闭|不会(?:变化|改变|重新开启)|仍然?关闭|状态不变";
    private static final String FAULT_RECORDING = localPair("故障|首次(?:通电|启动)|开不(?:了)?机|无法开机", "视频|录像");
    private static final String RECORDING_FORMAT =
            "一镜到底|不间断(?:录像|录制|拍摄)?|连续(?:录像|录制|拍摄)|剪辑|剪接|拼接|拼合|分段(?:录像|录制|拍摄)"
                    + "|(?:两段|多段|片段)[^。;?!，,\\r\\n]{0,8}接起来";
    private static final String REFUND_NOTIFICATION = "(?:退款|退费)(?:处理|审核|到账|进度|结果)?(?:的)?(?:通知|提醒|邮件)";
    private static final String NOTIFICATION_RECIPIENT =
            "谁(?:会|能|可)?(?:接收|收到)|(?:发给|通知)(?:谁|哪类)|哪(?:个|些|类)联系人|收件人|接收人|接收对象|抄送";
    private static final String REFUND_NOTICE_ADDRESSEE =
            "付款(?:人|联系人)|申请人|退款申请者|账号(?:管理员|联系人)|订单(?:创建者|联系人|经办人)|财务(?:主账号|联系人|人员)"
                    + "|项目会计|指定(?:人|联系人|收件人)|任意联系人";
    private static final String NOTICE_DELIVERY = "抄送|接收|收到|发送(?:给|至|到)|发给|发至|送达|通知(?:给|至)|(?:仅|只)通知";
    private static final String PART_REPLACEMENT = "补发|补件|补寄|缺件";
    private static final String DISPATCH_PRIORITY = "优先(?:级|顺序)?|(?:时间)?先后(?:顺序|排序)?|排序|排队|顺序|(?:谁|哪台|哪个)先补";
    private static final String DISPATCH_ORDER_BASIS =
            "(?:按|依照|依据|根据)[^。;?!，,\\r\\n]{0,18}(?:签收|确认|登记|申请|提交|受理)[^。;?!，,\\r\\n]{0,8}"
                    + "(?:时间|先后|顺序)";
    private static final String EXPLICIT_DISPATCH_ORDER =
            localPair(DISPATCH_ORDER_BASIS, DISPATCH_PRIORITY) + "|先到先得|(?:无|不(?:设|区分|按))固定(?:的)?(?:优先级|顺序)";
    private static final String SHIPPING_DAMAGE = "运输损伤|运输受损|运输破损|到货受损|到货破损|运输损坏|运输破坏";
    private static final String INNER_PACKING = "泡棉|缓冲(?:材料|填料|衬垫)|防震(?:材料|填料|内衬)|内衬|填充物|填料";
    private static final String PACKING_REPLACEMENT = "更换|换掉|替换|换成|改用|代替|必须(?:原样)?保留|应保留";
    private static final String OUTER_PACKING = "外箱|外包装|原箱|外盒";
    private static final String OUTER_PACKING_ALONE =
            "(?:只|仅|单独)(?:留|保留|保存)|(?:与|和)(?:内衬|泡棉|内填料)一并";
    private static final String OUTAGE_REPORT = "报障|报修|报故障|故障报告";
    private static final String DISCONNECTION = "断线|掉线|断网|失联|停网|网络故障|网络中断";
    private static final String INTERMITTENT_OUTAGE =
            localPair(DISCONNECTION, "间歇(?:性)?|反复|多次|[两二三四五几数]次|[两二三四五几数]回|每次|各次");
    private static final String OUTAGE_START = "故障开始时间|开始时间|开始时刻|断线时间|开障时间|发生时刻|这个时刻|该时刻";
    private static final String OCCURRENCE_SELECTION =
            "最(?:长|短|早|晚)(?:的)?(?:一|这|那)?(?:次|回|笔)|第[一二三]次|首次|第一次|最后一次|末次|"
                    + "逐(?:次|一)|(?:每|各)次|分别记录|(?:怎么|怎样|如何)(?:选择?|填写?|记录)";
    private static final String CHOSEN_OUTAGE =
            "最(?:长|短|早|晚)(?:的)?(?:一|这|那)?(?:次|回)|第[一二三]次|首次|最后一次|末次|逐次|每次|各次|分别";
    private static final String REFUND_BASIS = "(?:退款|退费)(?:计算|核算)?(?:基数|基准|金额|口径)|可退金额";
    private static final String ITEM_VALUE =
            "零售价|标价|市场价|票面金额|面值|优惠券(?:面额)?|券面(?:额|金额)|返利|积分(?:折抵额|价值)?|税金|运费|附加费";
    private static final String INCLUDED_VALUE =
            "(?:不)?(?:计入|纳入|算入|算进|并入)|算不算(?:入|进)?|作为(?:一部分|基数)";
    private static final String LOSS_VALUE = "核损(?:金额|款项)?|损失(?:金额|款项)|(?:理赔|补偿|赔付|赔偿)(?:金额|基数|款项)";
    private static final String OTHER_COMPENSATION =
            "(?:承运商|承运方|物流公司|保险(?:方|公司)|第三方)(?:的)?(?:已付|支付的)?(?:赔偿|赔付|理赔|补偿|赔款)";
    private static final String OFFSET_VALUE =
            "(?:不)?(?:扣除|扣掉|减掉|减去|抵扣|折抵|抵减|冲抵)|相抵|扣不扣|抵不抵";
    private static final String OUTSIDE_NOTICE =
            "(?:撤线|拆线)(?:告知|通知|函)|告知书|通知书|通知函|书面通知|(?:这|该|此)份(?:告知|通知)";
    private static final String NOTICE_SERVICE = "送达|交付|转交|递交|通知(?:给|至)|提供给";
    private static final String SERVICE_OWNER =
            "谁|哪(?:一)?方|哪(?:个|家)(?:单位|机构)|由[^。;?!，,\\r\\n]{0,12}(?:还是|或由)";
    private static final String NAMED_SENDER = "客户(?:经理)?|运营方|服务商|物业|客服人员|承包商|施工方|售后";
    private static final String ACKNOWLEDGEMENT = "签收回执|签收证明|签收凭据|收悉回执|回执|签收单";
    private static final String ACQUIRE_RECEIPT = "取得|获取|拿到|索取|出具|提交|提供|保存|保留|留存";
    private static final String SEPARATE_ORDERS = CROSS_ORDER
            + "|不同(?:订阅|采购|服务|付款)订单|独立订单(?:号)?|各自(?:有)?(?:独立|不同)订单号|按订单|每(?:笔|张)订单";
    private static final String CONSOLIDATED_BILLING = "合并|归并|合开|汇总|一起|统一|集中|分别|分开|单独"
            + "|合成一(?:张|份)|合开一(?:张|份)";
    private static final String SECONDARY_SERVICE =
            "(?:备用|备选|临时|替代|应急)(?:线路|专线|链路|网络|通道|接入|节点|服务|设备)";
    private static final String PROVIDE_OR_SWITCH =
            "提供|安排|开通|切(?:换|至|到|给)|启用|借用|分配|转(?:接|入|用)";
    private static final String SERVICE_LEVEL = "带宽|速率|容量|时段|可用性|合同标准";
    private static final String GUARANTEE_LEVEL = "保证|保障|保留|保持|达到|不低于|降到|降低|相同|一致|沿用";
    private static final String ARTIFACT = "结果|记录|凭(?:据|证)|证据|证明|报告|材料|附件";
    private static final List<String> ARTIFACT_FORMATS = List.of("截图|截屏", "纸质原件", "原始(?:文件|数据)|导出件",
            "电子副本", "复印件", "扫描件", "\\bPDF\\b", "\\bJPE?G\\b", "\\bPNG\\b", "\\bCSV\\b");
    private static final String SUBMIT_FORMAT =
            "作为|当作|充当|替代|提交|上传|报送|接受|认可|使用|允许|保存|归档";
    private static final String REQUIRE_FORMAT = "格式|文件类型|数据类型|档案类型";
    private static final String UNRESTRICTED_FORMAT = "不限(?:制)?格式|格式不限|格式无要求";
    private static final String UNRESOLVED_CLAIM =
            "是否|能否|可否|会不会|有没有|待(?:确定|核实|核验|确认)|另行确认|以(?:人工)?确认结果为准";

    private static final List<ScopedRequirement> FORMAT_REQUIREMENTS = ARTIFACT_FORMATS.stream()
            .map(format -> rule(ARTIFACT, localPair(format, SUBMIT_FORMAT), resolvedClaim(ARTIFACT, formatDecision(format))))
            .toList();

    private static final List<ScopedRequirement> REQUIREMENTS = List.of(
            decision("换新|换货|替换设备|更换(?:全新)?设备",
                    localPair("指定|挑选|自选|选择|锁定|沿用|固定|限于|必须同一",
                            "(?:生产|制造|出厂|替换)(?:批号|批次)|指定批次|同一批(?:号|次)")),
            objectDecision(RENEWAL,
                    "(?:其他|其余|另一(?:笔|张|个)?|关联|别的)[^。;?!，,\\r\\n]{0,8}(?:" + RENEWAL + "|扣款|订阅|订单)",
                    "暂停|中止|停扣|停止|冻结|拦截|暂缓|继续扣款|照常扣款|仍会扣款"),
            rule(COMPLAINT, MERGE_REQUEST, scopedClaim(COMPLAINT, stated(MERGING_TICKETS))),
            rule(inSentence(TRAFFIC, VENDOR_TRAFFIC), ACCOUNTING_EXCLUSION + "|(?:扣掉|减掉)这部分[^。;?!，,\\r\\n]{0,5}再算",
                    scopedClaim(VENDOR_TRAFFIC, localPair(TRAFFIC, ACCOUNTING_EXCLUSION))),
            objectDecision("检测|诊断|验机|送检|维修", DATA, "清空|清除|抹除|删除|擦除|格式化|恢复出厂"),
            objectDecision("检测|诊断|验机|送检|维修", DATA, "保留"),
            objectDecision("检测|诊断|验机|送检|维修", DATA, "备份"),
            objectDecision("余额|余款|结余", "余额|余款|结余",
                    "限定|仅(?:用于|限用于|可用于)|适用(?:范围|产品)|抵扣?|冲抵|跨产品|通用|用(?:于|在)[^。;?!，,\\r\\n]{0,6}"
                            + "(?:云服务器|云服务|软件|订阅|续费|其他产品)"),
            decision("补发|补寄|缺件|缺(?:少)?配件",
                    localPair("停工|停产|误工|工时|业务损失|造成(?:的)?损失", "补偿|赔偿|赔付|补贴")),
            decision("改期|改约|改时间|重新(?:排期|安排)|施工(?:排期|预约)",
                    localPair("保留|沿用|仍(?:然)?由|继续由|更换|换|调整|改派|重新指派",
                            "(?:这批|原(?:来(?:的)?|有(?:的)?)?|同一(?:个|批|组)?|之前(?:的)?)"
                                    + "(?:施工人员|班组|施工队|施工团队|安装人员|工程师)|施工(?:班组|人员|队伍|团队)")),
            rule("发票|开票", localPair("拆分|拆开|分拆|分开|分别|多开|分摊|不同抬头",
                            "(?:开|开具|发)(?:两|多|几|[2-9])(?:份|张)|发票|开票|不同抬头|多个抬头"),
                    scopedClaim("发票|开票", stated(
                            "(?:拆分|分拆|分别|分开)(?:开具|开票|开)(?:[^。;?!，,\\r\\n]{0,12}发票)?"
                                    + "|(?:拆成|拆分为|开具)(?:两|多|[2-9])(?:张|份)(?:电子)?发票"
                                    + "|仅(?:能|可|支持)开(?:具)?(?:一|1)(?:张|份)(?:电子)?发票"))),
            rule("退货|退回|退换|寄回", localPair(GIFT, PACKAGE_STATE),
                    scopedClaim("退货|退回|退换|寄回", GIFT_PRESERVATION)),
            rule(inSentence(SPEED_TEST, QUIET_NETWORK), WAIT,
                    scopedClaim(SPEED_TEST, localPair(QUIET_NETWORK, localPair(WAIT, WAIT_LIMIT) + "|" + NO_WAIT))),
            decision("中断|宕机|掉线|不可用", localPair("累计|累加|合计|合并|叠加|归并|分别计算|独立计算|计作一次",
                    "时长|中断|宕机|故障|区间|时间|服务额度|补偿")),
            decision("寄修|维修|送修", "自提|自取|不(?:用|走)邮寄|跳过邮寄|"
                    + localPair("前台|门店|现场|到店|维修(?:点|中心)", "取走|取回|领取|提货|取件|领回")),
            decision("归还|交回|退还|送还|交还", "恢复出厂(?:设置)?|重置(?:配置|设置)|"
                    + localPair("清空|清除|擦除|删除|抹除|还原|初始化", "配置|设置|数据")),
            REFUND_TICKET_WITHDRAWAL,
            decision("线下核实|现场核实|核实(?:单|记录)|现场验收", SIGNER),
            objectDecision(MANUAL_RENEWAL,
                    "周期(?:的)?起始|起始(?:日|时间)|生效(?:日|时间)|开始计费|开始(?:提供)?服务",
                    "指定|自选|选择|自定|另定|推迟|延后|顺延|固定|提前|可调整"),
            objectDecision("序列号|序号|机身编号|外箱标签",
                    "自行|自己|客户|用户|部署(?:组|人员)",
                    "刷写|刷机|刷固件|重刷|烧写|(?:升级|更新|更换)固件"),
            objectDecision("迁移|迁移预约", MIGRATION_RESOURCE,
                    "保留|继续预留|继续占用|继续持有|沿用|留到|继续有效|回收|释放"),
            rule("缺件|缺(?:少)?配件|补发|补寄|代用件|替代件|临时采购|自行采购",
                    "报销|实报实销|凭票结算|报账",
                    scopedClaim("补发|补寄|缺(?:少)?配件|缺件", statedObjectAction(
                            "自行(?:购买|采购)|先行(?:购买|采购)|代用件|替代件|垫付", "报销|实报实销|凭票结算|报账"))),
            objectDecision("报障|报修|故障申报", "报障(?:单|工单|记录)?|报修(?:单|工单)|故障工单",
                    WITHDRAW + "|由(?:运维|客服)(?:人员)?关闭"),
            decision("快照恢复|快照|磁盘恢复", "续跑|断点续传|断点恢复|接着(?:跑|继续|恢复)|从暂停[^。;?!，,]{0,8}(?:续|继续|接着)"
                    + "|从头(?:再)?(?:恢复|重做|发起)|重新(?:发起|启动)(?:恢复|任务|一次)"),
            objectDecision("维修|送修|过保", PARTS, BUY_PARTS),
            rule(inSentence(SPEED_TEST, MULTI_LINE), CONCURRENT_TEST,
                    scopedClaim(SPEED_TEST, statedObjectAction(MULTI_LINE, CONCURRENT_TEST))),
            objectDecision(INVOICE, "发票抬头|企业全称|工商全称|抬头",
                    "自动(?:换(?:成)?|替换|更正|修正|补全|回填|改写|修改|调整|同步)|保持原填"),
            rule(inSentence(SHIPPING_RETURN, CROSS_ORDER), JOINED_SHIPPING,
                    scopedClaim(SHIPPING_RETURN, statedObjectAction(CROSS_ORDER, JOINED_SHIPPING))),
            objectDecision("带宽|提速|降速", "公网(?:出口)?\\s*IP(?:地址)?|出口\\s*IP|固定\\s*IP|IP\\s*地址",
                    "保留|保持|不变|重新(?:分配|下发)|更换|变更|调整"),
            objectDecision("归还|交回|退还|送还|交还", "交回凭证|归还凭证|回执|签收单",
                    "合并|共用|共享|单独(?:开具|开|保留)?|分别(?:开具|开|保留)?|合用|共开"),
            INVOICE_CONTACT_SUBSTITUTION,
            rule(INVOICE, localPair(CONTACT_FIELD, FIELD_QUESTION), invoiceField("电子邮箱|电子邮件地址|收票邮箱|E-?MAIL")),
            rule(INVOICE, localPair(TAX_FIELD, FIELD_QUESTION), invoiceField("纳税人识别号|企业税号|税号")),
            rule(MANUAL_RENEWAL, CLOCK_CUTOFF, scopedClaim(MANUAL_RENEWAL, CLOCK_CUTOFF)),
            rule(EXCHANGE_AND_REFUND, PARALLEL_APPLICATIONS,
                    scopedClaim(EXCHANGE_AND_REFUND, stated(PARALLEL_APPLICATIONS))),
            rule(inSentence(COMPLAINT, EXTERNAL_PARTY), localPair(MATERIAL_ACCESS, COMPLAINT_MATERIAL),
                    scopedClaim(COMPLAINT_MATERIAL, statedObjectAction(EXTERNAL_PARTY, MATERIAL_ACCESS))),
            rule(inSentence(COMPLAINT, EXTERNAL_PARTY), CUSTOMER_CONSENT,
                    scopedClaim(COMPLAINT_MATERIAL, inSentence(EXTERNAL_PARTY,
                            localPair(MATERIAL_ACCESS, CUSTOMER_CONSENT)))),
            rule("退款|退费|返款", REFUND_INSTALLMENTS,
                    scopedClaim("退款|退费|返款", stated(REFUND_INSTALLMENTS))),
            rule(SPEED_TEST, localPair(NETWORK_ADAPTER, ADAPTER_SPEC),
                    scopedClaim(SPEED_TEST, localPair(NETWORK_ADAPTER, ADAPTER_REQUIREMENT))),
            rule(DEVICE_LOG, localPair(RETENTION, "多久|多少|多长|几(?:个)?(?:天|日|周|月|年)|期限|时限|工单关闭后"),
                    scopedClaim(DEVICE_LOG, localPair(RETENTION, RETENTION_REQUIREMENT))),
            rule("重复(?:扣款|入账|支付)|两(?:笔|次)(?:支付|扣款)|对账|折算",
                    localPair(CONVERSION, RATE_REFERENCE + "|哪(?:个|天|一日)|如何|怎么|换算(?:口径|依据)?"),
                    scopedClaim("重复(?:扣款|入账|支付)|两(?:笔|次)(?:支付|扣款)|对账|折算",
                            localPair(CONVERSION, RATE_REFERENCE))),
            rule("迁址|搬迁|移机|迁(?:到|去|入|往)|" + SURVEY, localPair(SURVEY, SURVEY_REUSE),
                    scopedClaim(SURVEY_CHANGE, statedObjectAction(SURVEY, SURVEY_REUSE))),
            rule(INVOICE, localPair(EMAIL, EMAIL_OWNERSHIP),
                    scopedClaim(INVOICE, statedObjectAction(EMAIL, EMAIL_OWNERSHIP))),
            resendingInvoiceField("发票号(?:码)?|发票编号|票号"),
            resendingInvoiceField("开票日期|开票时间|出票日期|出票时间"),
            rule(SERIAL_MARK, localPair(ISSUE_PROOF, WRITTEN_PROOF),
                    scopedClaim(SERIAL_MARK, stated(localPair(ISSUE_PROOF, WRITTEN_PROOF)))),
            rule(inSentence(SERIAL_MARK, localPair(SEAL, WRITTEN_PROOF)), localPair(ISSUE_PROOF, WRITTEN_PROOF),
                    scopedClaim(SERIAL_MARK, stated(localPair(ISSUE_PROOF, localPair(SEAL, WRITTEN_PROOF))))),
            rule(MANUAL_PAYMENT, localPair(AUTORENEW_STATE, AUTORENEW_CHANGE),
                    scopedClaim(MANUAL_PAYMENT, localPair(AUTORENEW_STATE, AUTORENEW_CHANGE))),
            rule(FAULT_RECORDING, RECORDING_FORMAT,
                    scopedClaim(FAULT_RECORDING, stated(RECORDING_FORMAT))),
            rule(REFUND_NOTIFICATION, NOTIFICATION_RECIPIENT,
                    scopedClaim(REFUND_NOTIFICATION, statedObjectAction(REFUND_NOTICE_ADDRESSEE, NOTICE_DELIVERY))),
            rule(PART_REPLACEMENT, localPair(PART_REPLACEMENT, DISPATCH_PRIORITY) + "|"
                            + localPair("签收时间|确认缺件(?:的)?时间|缺件确认(?:的)?时间|受理时间", DISPATCH_PRIORITY),
                    scopedClaim(PART_REPLACEMENT, EXPLICIT_DISPATCH_ORDER)),
            rule(INNER_PACKING, localPair(INNER_PACKING, PACKING_REPLACEMENT),
                    scopedClaim(SHIPPING_DAMAGE, statedObjectAction(INNER_PACKING, PACKING_REPLACEMENT))),
            rule(INNER_PACKING, localPair(OUTER_PACKING, OUTER_PACKING_ALONE + "|足够|够不够|是否够"),
                    scopedClaim(SHIPPING_DAMAGE, statedObjectAction(OUTER_PACKING, OUTER_PACKING_ALONE))),
            rule(inSentence(OUTAGE_REPORT, INTERMITTENT_OUTAGE), localPair(OUTAGE_START, OCCURRENCE_SELECTION),
                    scopedClaim(localPair(OUTAGE_REPORT, INTERMITTENT_OUTAGE), localPair(OUTAGE_START, CHOSEN_OUTAGE))),
            amountTreatment(REFUND_BASIS, ITEM_VALUE, INCLUDED_VALUE),
            amountTreatment(LOSS_VALUE, OTHER_COMPENSATION, OFFSET_VALUE),
            rule(OUTSIDE_NOTICE, localPair(SERVICE_OWNER, NOTICE_SERVICE),
                    resolvedClaim(OUTSIDE_NOTICE, "(?:由|应由|须由)\\s*(?:" + NAMED_SENDER + ")" + CLAIM_GAP
                            + "(?:" + NOTICE_SERVICE + ")")),
            rule(OUTSIDE_NOTICE, localPair(ACKNOWLEDGEMENT, ACQUIRE_RECEIPT),
                    resolvedClaim(OUTSIDE_NOTICE, statedObjectAction(ACKNOWLEDGEMENT, ACQUIRE_RECEIPT))),
            rule(inSentence(INVOICE, SEPARATE_ORDERS), localPair(INVOICE, CONSOLIDATED_BILLING),
                    resolvedClaim(SEPARATE_ORDERS, statedObjectAction(INVOICE, CONSOLIDATED_BILLING))),
            rule(SECONDARY_SERVICE, localPair(SECONDARY_SERVICE, PROVIDE_OR_SWITCH),
                    resolvedClaim(SECONDARY_SERVICE, statedObjectAction(SECONDARY_SERVICE, PROVIDE_OR_SWITCH))),
            rule(SECONDARY_SERVICE, localPair(GUARANTEE_LEVEL, SERVICE_LEVEL),
                    resolvedClaim(SECONDARY_SERVICE, statedObjectAction(SERVICE_LEVEL, GUARANTEE_LEVEL))),
            rule(ARTIFACT, localPair(ARTIFACT, REQUIRE_FORMAT), resolvedClaim(ARTIFACT,
                    formatDecision(String.join("|", ARTIFACT_FORMATS)) + "|" + UNRESTRICTED_FORMAT)));

    private PolicyConditionCoverage() {
    }

    static List<Condition> requested(String part, String precedingPart) {
        if (!QUESTION.matcher(part).find()) {
            return List.of();
        }
        String context = precedingPart + "," + part;
        return Stream.concat(REQUIREMENTS.stream(), FORMAT_REQUIREMENTS.stream())
                .filter(rule -> rule.scope().matcher(context).find())
                .map(ScopedRequirement::condition)
                .filter(condition -> condition.request().matcher(part).find())
                .toList();
    }

    static boolean invoiceContactAlternative(String part, String precedingPart) {
        return QUESTION.matcher(part).find()
                && INVOICE_CONTACT_SUBSTITUTION.scope().matcher(precedingPart + "," + part).find()
                && INVOICE_CONTACT_SUBSTITUTION.condition().request().matcher(part).find();
    }

    static boolean asksRefundTicketWithdrawal(String part) {
        return REFUND_TICKET_WITHDRAWAL.condition().request().matcher(part).find();
    }

    private static ScopedRequirement refundTicketWithdrawal() {
        String action = "(?:" + WITHDRAW + ")";
        String ticket = TICKET_DETERMINER + REFUND_TICKET;
        String verbFirst = action + "\\s*" + ticket;
        String objectFirst = ticket + "\\s*" + REVIEW_STAGE + "\\s*";
        String questionModal = "(?:是否|能否|可否|如何|怎么|能不能|还(?:能|可)|能|可以|可|允许|支持|不能|不得)?";
        // “取消新单，登记退款工单” names two actions with different objects.
        String request = verbFirst + "|" + objectFirst + questionModal + "\\s*" + action;
        String evidence = stated(verbFirst) + "|" + objectFirst + "(?:" + DECISION + ")\\s*" + action
                + "|(?:" + DECISION + ")\\s*(?:把|将)" + objectFirst + action;
        return rule("退款|退费", request, scopedClaim("退款|退费", evidence));
    }

    private static String invoiceField(String field) {
        return "(?s)^(?=.*(?:" + INVOICE + ")).*(?:请|须|应|必须|需要|还需|仅(?:可|能))"
                + "[^。;?!，,\\r\\n]{0,6}(?:提供|填(?:写)?|使用|提交)"
                + "[^。;?!\\r\\n]{0,35}(?:" + field + ")";
    }

    private static ScopedRequirement decision(String scope, String detail) {
        return rule(scope, detail, scopedClaim(scope, stated(detail)));
    }

    private static ScopedRequirement resendingInvoiceField(String field) {
        String detail = localPair(field, DOCUMENT_CONTINUITY);
        return rule(inSentence(DOCUMENT_RESEND, INVOICE + "|" + field), detail,
                scopedClaim(localPair(DOCUMENT_RESEND, INVOICE + "|" + field), detail));
    }

    private static ScopedRequirement objectDecision(String scope, String object, String action) {
        return rule(scope, localPair(object, action), scopedClaim(scope, statedObjectAction(object, action)));
    }

    private static ScopedRequirement amountTreatment(String basis, String component, String action) {
        return rule(basis, localPair(component, action), resolvedClaim(basis, statedObjectAction(component, action)));
    }

    private static String formatDecision(String format) {
        return statedObjectAction(format, SUBMIT_FORMAT)
                + "|(?:格式(?:为|须为|仅限)|支持格式(?:为|包括)|不(?:接受|认可|能上传)|仅接受)"
                + SEGMENT + "(?:" + format + ")";
    }

    private static String statedObjectAction(String object, String action) {
        String declaredEffect = "(?:" + object + ")" + CLAIM_GAP + "(?:" + DECISION + ")" + CLAIM_GAP
                + "(?:" + action + ")";
        return stated(localPair(object, action)) + "|" + declaredEffect;
    }

    private static String stated(String detail) {
        return linked(detail, DECISION, CLAIM_GAP);
    }

    private static ScopedRequirement rule(String scope, String request, String evidence) {
        return new ScopedRequirement(Pattern.compile(scope),
                new Condition(Pattern.compile(request), Pattern.compile(evidence)));
    }

    private static String localPair(String first, String second) {
        return linked(first, second, SEGMENT);
    }

    private static String linked(String first, String second, String gap) {
        return "(?:(?:" + first + ")" + gap + "(?:" + second + ")|(?:" + second + ")" + gap + "(?:" + first + "))";
    }

    private static String inSentence(String context, String condition) {
        String sentence = "[^。;?!\\r\\n]*";
        return "(?:^|[。;?!\\r\\n])(?=" + sentence + "(?:" + context + "))" + sentence + "(?:" + condition + ")";
    }

    private static String scopedClaim(String scope, String claim) {
        return scopedClaim(scope, claim, "");
    }

    private static String resolvedClaim(String scope, String claim) {
        return scopedClaim(scope, claim, UNRESOLVED_CLAIM);
    }

    private static String scopedClaim(String scope, String claim, String unresolved) {
        String start = "(?:^|[。;?!，,\\r\\n])";
        String segment = "[^。;?!，,\\r\\n]*";
        String decision = unresolved.isEmpty() ? "" : "(?!" + segment + "(?:" + unresolved + "))";
        // A comma can connect a condition to its consequence only when the lead-in establishes applicability.
        String leadIn = segment + "(?:" + scope + ")" + SEGMENT + "(?:时|前|后|期间|情况下|情形下)\\s*[,，]";
        return start + "(?:" + decision + "(?=" + segment + "(?:" + scope + "))" + segment
                + "|" + leadIn + decision + segment + ")"
                + "(?:" + claim + ")";
    }

    private record ScopedRequirement(Pattern scope, Condition condition) {
    }
}
