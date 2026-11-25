
# 播放窗口日志链（调试用）

悬浮窗播放涉及的链路比较长（平台事件 → 窗口创建 → Surface → 解码器配置 → 帧渲染 → 停止销毁），
任意一环出问题都表现为"窗口不出来 / 黑屏 / 卡住 / 异常关闭"。为此给整条链路加了统一日志入口
`com.paperless.util.PlayerLog`，一次播放的所有日志共用一个会话 ID。

## 抓取日志

全部播放链路日志都在 `PlayWin` 前缀下：

```shell
# 实时查看整条播放链路
adb logcat -c && adb logcat -s PlayWin

# 导出一份完整日志（推荐：出问题后直接发给开发定位）
adb logcat -d -s PlayWin > playwin.log

# 只看某一次播放（会话 ID 见日志中的 S 编号）
adb logcat -d -s PlayWin | findstr "S3"
```

## 日志格式

```
PlayWin: [窗口][S3][4.312s][main] addView 成功 窗口=720x1280
PlayWin: [解码][S3][4.418s][VideoDecodeThread-0] 解码器启动成功 耗时=63ms 总耗时(自解码线程启动)=112ms，等待首帧输出
PlayWin: [帧][S3][4.501s][VideoDecodeThread-0] 首帧已渲染（解码器配置完成到首帧耗时=83ms）
```

| 字段 | 含义 |
| --- | --- |
| `PlayWin` | logcat TAG，统一过滤用 |
| `[窗口]` | 链路环节：`事件` `窗口` `Surface` `解码` `帧` `渲染` `控制` `同屏` |
| `[S3]` | 播放会话 ID，每次真正新建播放窗口 +1；`[S-]` 表示未开窗（如 App 启动期的日志） |
| `[4.312s]` | 距该会话第一条日志的耗时，用来定位卡在哪一步、这一步花了多久 |
| `[main]` | 线程名：`main` 主线程、`VideoDecodeThread-N` 解码线程、其他为 JNI 回调线程 |

## 链路环节与关键日志

| 环节 | 关键日志 | 说明 |
| --- | --- | --- |
| 事件入口 | `收到媒体播放通知 res=…` / `收到流播放通知 res=…` | 平台推送的播放指令，含强制播放标记；`res != 0` 会被明确记为"忽略" |
| 窗口创建 | `===== 播放窗口创建开始 … 会话=S3` … `===== 播放窗口创建完成` | 起止成对，包含窗口尺寸/位置/type/flags、设备上下文、`addView` 结果 |
| 复用窗口 | `复用已有播放窗口，仅更新标题与播放标记` | 第二次播放指令未新建窗口，只改标题和播放标记 |
| Surface | `surfaceCreated: Surface 有效=…` / `surfaceDestroyed: Surface 被销毁` | Surface 回调，`surfaceDestroyed` 会触发解码资源释放 |
| 解码准备 | `首帧/关键帧触发解码器配置 上报尺寸=… 变化项=[…]` | 说明为何重新配置解码器（未配置/宽高变化/旋转变化/mime变化） |
| 解码配置 | `configureCodec: 解码器启动成功 耗时=…` | 含 `isSupported`、上报尺寸、旋转、显示尺寸与比例 |
| 首帧 | `首帧已渲染（解码器配置完成到首帧耗时=…）` | **有没有出画面的分水岭**；此条不出现即"解码/渲染没起来" |
| 帧率 | `帧率上报：每秒帧数 resId=0 FPS=25` | 上游是否持续推帧的直观指标 |
| 等比适配 | `resetPlayerViewRenderSize: 视频源=… 窗口上限=… 适配后=…` | 画面拉伸/黑边的定位点（含缩放系数与两个比例） |
| 交互 | `用户点击暂停/继续播放/拖动进度/退出播放 …` | 每个操作都记录了随之下发的 JNI 调用与参数 |
| 同屏 | `开始同屏确认: 勾选目标数=… 目标=[…]` | 同屏目标列表、剔除同视频源、实际调用的 `mediaPlay/streamPlay` |
| 停止销毁 | `===== 播放窗口销毁开始 会话=S3` … `销毁完成` + `dismiss 调用来源` | 起止成对并打印调用栈，解决"窗口莫名消失" |

## 常见问题定位

| 现象 | 先看这几条 |
| --- | --- |
| 窗口完全不出来 | 有 `收到…播放通知` 但无 `播放窗口创建开始` → 事件被 `res != 0` 过滤；有 `创建开始` 无 `addView 成功` → 悬浮窗权限问题（日志会打印异常） |
| 窗口出来但黑屏 | 无 `surfaceCreated` → Surface 未创建；有 `解码器启动成功` 无 `首帧已渲染` → 解码无输出；`解码线程持续取不到帧` → 上游没推帧 |
| 画面拉伸/有黑边 | `resetPlayerViewRenderSize` 的"视频源/窗口上限/适配后"三个尺寸，以及 `applyPlayerViewRenderSize: 视频源尺寸未知，跳过适配` |
| 窗口自己消失 | `收到…停止通知` → `已安排 500ms 后延迟销毁` → `延迟销毁到期`；`dismiss 调用来源` 会打印调用栈 |
| 卡顿/丢帧 | `帧率上报：…FPS=`；`队列已满且无非关键帧可移除，本帧被丢弃`；`本轮解码未渲染新画面` |

## 开关与约定

- 开关（**默认关闭**）：`SdkConfig.playLogEnable = true` 打开；另保留 `PlayerLog.enable`（运行期）与 `PlayerLog.ENABLE`（编译期），三者是「与」关系。
  ```kotlin
  // 依赖方 App 启动处，需要排查播放问题时打开
  SdkConfig.playLogEnable = true
  ```
- 低频约束：逐帧、触摸移动、队列溢出等高频日志均已节流（默认 1~2 秒一条），不会刷爆 logcat。
- 新增链路日志时统一用 `PlayerLog.i("环节标签", "…")`，需要会话 / 耗时 / 线程前缀时不要再手写 `LogUtils`。
- 兼容：原 `LogUtils` 日志全部保留，新链路日志只做追加，不影响既有排查习惯。

### 高频回调日志开关（`SdkConfig.logEnable`，**默认已关闭**）

`Call` / `BaseJni` 里有 8 处跟随**每次 native 回调**打印的日志，实测占依赖方 App 全部日志量的 **56%**，
其中 `Call.error_ret` 有很大比例是 `ret=0`（正常返回），排查价值低，因此**默认关闭**：

| 位置 | 内容 | 实测频率 |
| --- | --- | --- |
| `Call.error_ret` | `error_ret：type=…,method=…,ret=…` | ~3.4 次/秒（43% 是 ret=0） |
| `Call.callback_method` | `callback_method：type=…,method=…,datalen=…` | ~1 次/秒 |
| `Call` | 后台接收包长、队列已满移除最旧帧 | 随收包频率 |
| `BaseJni` | 查询设备硬件信息成功/失败、参会人权限查询失败、参会人颜色 | 随调用频率 |

```kotlin
// 依赖方按需打开（建议跟随自己的"调试开关"，默认保持 false）
SdkConfig.logEnable = true
```

> 关闭它**不影响任何功能**，只是不再打印上述日志；需要排查回调/权限问题时再打开。

### 2.5.30
#### 协议更新
   - 同步最新 `sdk/protobuf`、生成的 Java protobuf 类、`ProtocalData.h` /
     `meetinterface_type.h`，并更新接口对照表 xlsx
   - 新增会议类型 `Pb_MeetType`（一般、机密、党委会、常委会、董事会、专委会、财审会、
     政务、法务、企业、学校、机构、自由，以及自动结束/保密/自动开始标志）；
     `secrecy` 字段语义调整为会议类型
   - 新增语音转写控制码 `Pb_Recognition_oper`，文本广播 JSON 模式扩展到
     `Pb_ResShowMode_file` / `notify` / `recogn` / `notifynewvote` / `closeVote` / `skipnewvote`
   - 签到新增 `Pb_meet_signin_ask`（请假）、`Pb_meet_signin_late`（迟到）、
     `Pb_meet_signin_complex`（复合签到），新增 `pbui_Type_ComplexSignInHdrInfo` 及
     `cmplexdata` 字段
   - 上传新增 `userdata`、`md5` 参数；投票新增 `Pb_MEET_AVOTEBASE_FLAG_BIGPER`，
     补充批量发起/结束投票说明；公共自定义数据新增会议、文件类型
#### 常用参会人分组（多层级）
   原有单层分组接口保留，新增多层级分组树协议：
   - 新类型
     - `Pb_TYPE_MEET_INTERFACE_PEOPLEGROUPTREE`（85）：常用人员分组树
     - `Pb_TYPE_MEET_INTERFACE_MEMBERGROUPTREE`（86）：参会人员分组树
   - 新消息
     - `pbui_Item_PeopleGroupTreeNode` / `pbui_Type_PeopleGroupTree`
     - `pbui_Item_MemberGroupTreeNode` / `pbui_Type_MemberGroupTree`
     - 节点字段：`id`、`parentid`（0 表示根）、`flags`、`name`、`ext`（UTF-8 JSON）
     - 树字段：`meetingid`、`repeated item`
   - 操作方法：`add` / `del` / `modify` / `query`
     - `query` 请求传 `meetingid`：常用人员分组为 0，参会人员分组传当前会议 ID
     - 新增/修改/删除传 `item` 列表；删除时可带 `GROUP_NODE_FLAG_DEL_SUBTREE` 删除整棵子树
   - 节点 flags
     | 常量 | 值 | 说明 |
     | --- | --- | --- |
     | `GROUP_NODE_FLAG_KEEP_NAME` | `0x1` | 修改时保留原名称 |
     | `GROUP_NODE_FLAG_KEEP_EXT` | `0x2` | 修改时保留原扩展数据 |
     | `GROUP_NODE_FLAG_KEEP_PARENT` | `0x4` | 修改时保留原父节点 |
     | `GROUP_NODE_FLAG_DEL_SUBTREE` | `0x8` | 删除时同时删除所有子分组 |
   - 底层结构（C++）
     - `PD_GroupNode_V2`、`PD_GroupList_V2`、`PD_GroupTree_Query_V2`
     - `STAGE_PeopleGroup2` / `STAGE_MemberGroup2`
     - 通知类型：`groupofpeople2_change`（0x40）、`groupofmember2_change`（0x41）
   - 名称最大 255 字节，扩展数据最大 8192 字节
   > 本轮主要同步协议与生成的 protobuf 类型；调用方可使用 `Call.callMethod` +
   > `InterfacePerson` / `InterfaceMember` 中的新消息进行查询和增删改。
#### App Demo
   - ONLYOFFICE 设置新增文档 key 输入，默认按
     `会议ID-参会人ID-目录ID-文件ID-时间戳` 生成，支持手动修改和持久化

### 2.5.29
#### 库更新
   - 新增底层 native 日志运行期开关，默认关闭
     - `control.h` 中 `logable` 宏由编译期常量改为指向 `g_logable`
     - `jni_wallet_netinit.cpp` 新增 `g_logable` 及对应的 JNI 实现
     - 同步更新 `libmeetcoreAnd.so`
#### 新增
1. `Call.setLogable(enable: Boolean)`
   - 运行期打开/关闭底层 native 日志，默认关闭，可随时调用
2. `Call.getLogable(): Boolean`
   - 查询当前 native 日志开关状态
#### 说明
   - `SdkConfig.logEnable` 控制 Java 侧高频回调日志；native `logable` 控制 C++ 底层日志，两者相互独立
   - App Demo 首页增加「库日志开关」复选框，可直接验证运行期开关
   - `app/src/main/assets/client.ini` 的 `[loghttp]` / `task_*` 为本地日志联调配置；生产构建请将 `[loghttp]` 的 `enable` 置 0 或删除该配置

### 2.5.28
#### 修复
   - 修复 `BaseJni.queryFileByDatabase`（`DBSERACH`/`SEARCH`）异步回调导致的**原生 SIGSEGV**
     - 崩溃栈：`HandleDBSearch → meetcore_callback → CallbackFunc`（JNI 回调），fault PC 落在 `libart.so`
     - 触发条件：回调密集 + 与其他原生调用并发（单次调用不易复现）
     - 更新 `libmeetcoreAnd.so`、`libPBmeetcoreAnd.so`（2026-11-12）
#### 验证
   - demo 压测（3 后台线程 × 100 次 + 主线程 50 次 + 并发原生查询负载）：
     修复前 3/3 轮崩溃；修复后 3/3 轮完成，每轮 350 次查询 / 350 次响应 / 0 错误 / 0 崩溃
   - 恒迅启动场景（7 个会议并发查询）：7 次查询 / 7 次响应，0 崩溃
   - 详细报告：`docs/dbsearch-jni-crash-report.md`

### 2.5.27
#### 库更新
   - 添加按会议ID查询服务端该会议下所有目录及文件信息的接口（异步回调返回）
#### 新增
1. `BaseJni.queryFileByDatabase(meetId: Int, json: String)`
   - 发起数据库查询：`(TYPE_MEET_INTERFACE_DBSERACH, METHOD_MEET_INTERFACE_SEARCH)`
   - 请求 json：`{"type":4,"meetid":1,"excludedir":[1,3]}`，`type=4` 即
     `InterfaceBase.Pb_DBSearch_Type.Pb_DBSEARCH_TYPE_MEETFILE_VALUE`（返回指定会议的所有目录文件）
   - 结果为**异步通知**，监听 `Pb_TYPE_MEET_INTERFACE_DBSERACH` +
     `Pb_METHOD_MEET_INTERFACE_SEARCH`，报文为 `InterfaceBase.pbui_Type_SmartJsonProtolNotify`，
     `json` 字段格式：
     ```json
     {"type":4,"meetid":1,
      "item":[{"dirid":1,"name":"目录名称","parentid":0,"dirpos":1,
               "item":[{"fileid":"0x6b00001","name":"文件名称","md5":"d41d8cd98f00b204e9800998ecf8427e","size":102400}]}]}
     ```
   - `md5` 为32位小写十六进制，取不到时不返回；`size` 单位为字节；无目录/无文件时 `item` 为空数组
   - 同步更新平台库文件、`meetuserdef.h` / `ProtocalData.h` 与 protobuf 定义

### 2.5.26
#### 库更新
   - 添加会议创建时间戳查询API，用于保证会议的唯一性
   - 将恒迅工程中新增的 PDF 批注相关方法上移到 `BaseJni`
#### 新增
1. `BaseJni.queryMeetingCreatetime(meetId: Int): String`
   - 查询指定会议的创建时间戳（微秒字符串），无数据或解析失败时返回空串
   - 数据模型：`com.paperless.data.json.MeetCreateTimeJson`
   - 数据来源：复合公共自定义数据 `Pb_COMPLEX_PUBLIC_TYP_MEET` + `Pb_CMX_PUBMEET_DATAID_BASE`
2. `BaseJni` 新增 PDF 批注相关方法（由恒迅工程上移，签名与实现与其保持一致）
   - `pdfArtBoardFigure` / `pdfArtBoardInkFigure` / `pdfArtBoardErase` / `pdfArtBoardUndo`
   - `pdfArtBoardDel` / `pdfArtBoardRect` / `pdfArtBoardPicture`
   - 常量 `PDF_FIGURETYPE_ERASE` / `PDF_FIGURETYPE_UNDO`
3. `BaseJni.queryCurrentMemberId(): Int`（同样由恒迅工程上移）
#### 说明
   - `sdk/consumer-rules.pro` 增加 `com.paperless.data.json.**` 的 keep 规则（Gson 反射解析的模型不能被混淆）
   - 同步更新平台库文件与 protobuf 定义

### 2.5.13
#### 库更新
   - 添加pdf签名推送相关API
#### 新增
1. `com.paperless.data.repository.base.DataRepoManager`
   - 添加数据的监听管理：以实现调用方随时取的数据都是服务器中最新的数据
#### 修复
1. 双指缩放时的崩溃异常
   - 缩放范围算成空区间后 coerceIn 直接抛异常：`java.lang.IllegalArgumentException: Cannot coerce value to an empty range: maximum -99.9035 is less than minimum 99.9035.`
   - 对应`com.paperless.player.controller.PlayerControlView`中做修改
    ```kotlin
    view.translationX = if (maxTranslateX > 0f) {
        view.translationX.coerceIn(-maxTranslateX, maxTranslateX)
    } else {
        0f
    }
    view.translationY = if (maxTranslateY > 0f) {
        view.translationY.coerceIn(-maxTranslateY, maxTranslateY)
    } else {
        0f
    }
    ```

1.4.11
1. 使用`DecodeQueue`存取帧数据
2. 删除`decodeMap`相关数据

1.3.19
1. 优化悬浮窗播放控件

1.3.15
1. 上线悬浮窗窗口播放

1.3.10
1.`InterfaceCommondata.java`编码格式修正为`UTF-8`

1.3.9
1.`PlayerControlView`自定义播放器添加双指缩放的功能
2.`SdkConfig`添加相关配置参数

1.3.8
1. 添加新版本的会议统计
2. 添加复合全局自定义数据
3. 复合会议自定义数据
4. 添加升级包进度通知

1.3.3
- 更新64位`FFmpeg`库，解决找不到`OPUS`的问题
- 注释无效开发中的代码