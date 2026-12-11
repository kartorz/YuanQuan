# 源泉图像识别系统（YuanQuanVision）

家人用 Android 手机拍照、人工打标签，电脑用 CPU 训练图片分类神经网络，手机更新模型后离线识别。每轮查看验证准确率、混淆矩阵和错误照片，再补拍数据重新训练。

这是**整张照片分类**：一张照片选择一个主要类别，不会框出多个物体，也没有具体人物的人脸识别。第一轮建议只选 3～5 个类别。

## 目录

```text
desktop/
  server.py          局域网上传、同步标签、分发模型
  dataset.py         导入照片、查看元数据、纠正标签、删除照片与空标签
  data.py            SQLite 元数据、去重、固定数据集划分
  train.py           CPU 训练、导出 LiteRT、保存实验报告
  predict.py         电脑端识别一张新照片
  tests/             数据与 HTTP 处理测试
android/
  app/               Kotlin Android App
  build-apk.sh       Linux/macOS 构建脚本（首次下载 Gradle）
data/                运行后生成：照片、元数据、连接口令
runs/                训练后生成：每轮模型和报告
```

## 1. 启动电脑端

在项目根目录操作。需要 Python 3.10～3.13，推荐 Python 3.11 或 3.12；TensorFlow 官方 wheel 支持的 Linux x86_64 / Windows 电脑。Linux 可能需要先安装对应版本的 `python3-venv`。

```bash
python3 -m venv .venv
source .venv/bin/activate
python -m pip install -r desktop/requirements.txt
python desktop/server.py --labels cat dog rooster chair table
```

Windows 的环境激活命令为 `.venv\Scripts\activate`。后续所有 `python desktop/...` 命令都在根目录、已激活的环境中执行。

`--labels` 是**追加**而不是替换：以后要增加类别，重启服务时只写新类别即可，例如 `--labels 杯子`，旧标签、已上传的照片和连接口令都会保留。想一次加多个就继续往后排。

终端会显示端口 **8765** 和一串连接口令。查看电脑的 Wi-Fi / 有线局域网 IP，手机稍后填写例如 `http://192.168.1.10:8765` 和该口令。口令保存在 `data/server-token.txt`，重启服务不会改变。Linux 可用 `hostname -I` 查看地址，Windows 用 `ipconfig`。

手机和电脑连接同一个家庭局域网，电脑防火墙需要允许手机访问 TCP 8765；访客 Wi-Fi 的设备隔离可能阻断连接。手机不能填写 `localhost` 或 `0.0.0.0`。Android 模拟器访问宿主机通常使用 `http://10.0.2.2:8765`。

照片保存在本机，不调用云端识别 API。服务使用带口令的 HTTP，适合可信家庭局域网，请勿把端口直接暴露到公网。拍摄家人照片前取得同意。首次安装依赖、首次下载 MobileNetV2 权重和首次 Android 构建需要联网；之后拍照、标注、手机识别不需要互联网。

如果暂时只想收照片，可以仅安装 Pillow 后运行服务；TensorFlow 只在训练和电脑识别时需要：

```bash
python -m pip install 'Pillow>=11.1,<13'
```

## 2. 构建并安装手机 App

要求 Android 8.0+ 手机；构建使用 **JDK 17、Android SDK Platform 35、Gradle 8.9**。

用 Android Studio 打开 `android/` 目录，让 SDK Manager 安装 Platform 35，Gradle JDK 选择 17。工程包含 Gradle 版本配置，没有附带二进制 wrapper JAR；可以由 Android Studio 使用配置的 Gradle 分发版进行同步，也可以先使用下方脚本下载和构建。同步后连接手机、开启 USB 调试，点击 Run 安装。

Linux/macOS 命令行构建：先设置 `JAVA_HOME`、`ANDROID_HOME`（或在 `android/local.properties` 中设置 `sdk.dir=/你的/Android/SDK`），再执行：

```bash
bash android/build-apk.sh
```

脚本下载官方 Gradle 8.9 并比对官方 SHA-256；需要 `curl`、`unzip`、`sha256sum`。macOS 如缺少 `sha256sum` 可安装 coreutils，或直接在 Android Studio 构建。首次下载的 Gradle 缓存在 `android/.tools/`。

已安装 Gradle 8.9 的平台（包括 Windows）也可以直接执行：

```bash
gradle -p android :app:assembleDebug
```

工程名为 `YuanQuanVision`，应用包名 `com.yuanquan.vision`，桌面图标显示中文名「源泉图像识别系统」。APK 位于 `android/app/build/outputs/apk/debug/YuanQuanVision-debug.apk`，release 构建为同级 `release/YuanQuanVision-release.apk`。安装后打开 App 是主页，两个带图标的大按钮分别进入「训练」和「识别」；子页面左上角的返回箭头或系统返回键都会回到主页，在主页再按返回退出 App。

「训练」页用于采集、标注、上传和更新模型：

1. 填电脑地址、连接口令，点击「连接电脑 / 同步标签」。
2. 拍照或从相册选择图片。
3. **手动选择真实标签**，点击「保存照片与所选标签」。预测不会自动替代人工标签。
4. 点击「上传所有待传照片」。失败时保留队列，再点击即可继续；电脑对相同解码像素去重，重试不会重复入库。
5. 电脑训练完成后点击「下载 / 更新电脑训练的模型」。

「识别」页直接使用已经下载的模型：拍照或从相册选一张新照片，图片准备好后立即识别，显示概率最高的类别与百分比，并在下方列出接下来两个候选。页面顶部显示当前模型版本；还没有模型时会提示先到「训练」页下载。

照片和上传状态保存在 App 私有目录；卸载 App 或清除其数据会删除尚未上传的照片。照片只有点击「保存照片与所选标签」后才进入队列；识别页的照片只在缓存中，用于显示和推理，不会自动成为训练数据。App 通过系统相机和相册获取图片，不需要额外申请相机或整个相册的读取权限。上传状态针对当前这一台电脑，第一版不做多服务器同步。旋转屏幕或切换页面时，未保存的照片、识别结果和连接参数会保留；正在进行的上传或下载不可中断，完成后才能返回。

## 3. 收集数据与训练

每类至少 **5 张**才能划分数据并启动训练，实际建议先收集 **30～60 张以上**，尽量平衡各类别。改变拍摄角度、背景、距离和光线；连拍或同一场景的近似照片不要分散到训练、验证和测试中，否则结果会偏乐观。代码只能自动去除相同解码像素的重复图片，不能自动发现所有近似照片。

可以提前把暂时还没拍的类别加进标签表，不必等照片到位：

```bash
python desktop/dataset.py labels 杯子 键盘
```

下次启动服务时用 `--labels` 追加即可，旧标签、已上传照片和连接口令都会保留；`labels` 子命令在服务运行中执行也会立即生效（SQLite 使用 WAL，`/labels` 每次直接读库，无需重启），手机点「同步标签」就能看到。还没有照片的预留标签不会阻止训练：`train.py` 会跳过它们并打印提示；某类一旦有 1～4 张，仍会报「每类至少 5 张」——这是有意保留的数据质量门槛。

服务保持运行，另开一个终端，激活同一环境后执行：

```bash
python desktop/dataset.py stats
python desktop/train.py --epochs 12 --batch-size 8 --threads 2
```

默认使用 **MobileNetV2 α=0.35 的 ImageNet 预训练权重**，冻结卷积层，只训练最后的分类头。第一次会下载权重到 `data/keras-cache/`。这是迁移学习：家人的照片训练了自己的分类层，识别全程使用自己导出的模型。

想观察从随机权重开始学习的过程，或训练时无法下载预训练权重：

```bash
python desktop/train.py --architecture tiny --epochs 20 --batch-size 8 --threads 2
```

`tiny` 是三个卷积模块的小 CNN，从头训练，不需要预训练权重；小数据上效果通常比迁移学习差。两种架构都使用 CPU，时间取决于电脑和数据量，代码不保证某个准确率或训练时长。很老且不支持 TensorFlow wheel 所需 CPU 指令的电脑，需要换兼容环境。

首次划分每类约 **60% 训练、20% 验证、20% 测试**，结果写入 SQLite。后续已有照片的划分不变，新照片按内容哈希以同样比例分配。每轮都会生成一个新的模型版本，默认从初始权重训练；不是在上一轮模型上继续训练，也不会自动启动训练。

训练中的早停使用验证集损失。日常迭代查看验证报告；准备做最终评估时才添加：

```bash
python desktop/train.py --epochs 12 --evaluate-test
```

如果反复根据测试集错误调参或补数据，测试集也会参与人工决策，应重新收集一批独立照片作为最终评估。新增类别时，要给新类别收集足够数据并重新训练；旧模型仍然只认识原来的类别。

## 4. 查看实验、补数据、再训练

每轮结果存放在 `runs/<实验ID>/`：

| 文件 | 用途 |
| --- | --- |
| `report.html` | 浏览器直接打开：准确率、混淆矩阵、错误样本缩略图和照片 ID |
| `report.json` | 损失与准确率曲线数据、各类别混淆矩阵、错误清单 |
| `dataset.json` | 当轮数据快照：照片路径、标签、日期、来源、固定划分 |
| `config.json` | 训练参数、随机种子、TensorFlow 版本、标签顺序 |
| `model.keras` | Keras 模型，便于继续研究网络 |
| `model.tflite` | 实际手机推理使用的 float32 模型 |
| `metadata.json` | 标签顺序、输入格式、尺寸、模型 SHA-256 |
| `bundle.zip` | 手机下载的完整模型包，标签和模型一起更新 |

训练会用同一张验证图片对比 Keras 和导出的 LiteRT 输出；转换、校验和报告都成功后才更新 `runs/current.json`。上传服务读取这一指针提供最新完整模型。失败的训练不会覆盖之前已发布的模型。App 也会校验 SHA-256、输入输出类型和标签数量，安装失败会保留旧模型。

例如发现暗光下的猫容易认成狗，就补拍不同光线下的猫和狗，上传后重跑 `train.py`，比较两次 `report.html`。模型更新后可对**同一张新照片**再次识别，观察预测如何变化。

电脑也能用同一个 LiteRT 模型识别：

```bash
python desktop/predict.py /path/to/new-photo.jpg
python desktop/predict.py /path/to/new-photo.jpg --run 某次实验ID
```

输出前三个类别的分数。模型只在已知类别中做选择，未知物体也可能获得很高分；分数不能当成经过校准的正确概率。

## 5. 电脑端整理照片和标签

已有照片可以按类别文件夹导入：

```text
my_photos/
  cat/  001.jpg 002.jpg ...
  dog/  001.jpg 002.jpg ...
```

```bash
python desktop/dataset.py import my_photos
python desktop/dataset.py labels 猫 狗 公鸡 椅子 桌子
python desktop/dataset.py manifest > manifest.json
python desktop/dataset.py relabel 照片ID 正确标签
python desktop/dataset.py delete 照片ID [照片ID ...]
python desktop/dataset.py labels --remove 标签名
```

`labels` 默认只添加标签，不会重命名现有标签；`cat` 和 `猫` 是不同类别。选一套标签即可，不要把上面的中英文示例同时添加，除非确实需要这些独立类别。`labels --remove` 只能删除没有任何照片的标签，有照片时会拒绝并告诉你有几张；先 `delete` 掉该类的照片再删标签。添加后在手机上同步。纠正标签不会改变照片已有的训练/验证/测试归属。修改过评估集的错误标签后，旧报告保留原有结果，下轮会使用更正后的标签。

`delete` 同时删除 SQLite 记录和 `data/photos/` 里对应的 JPEG，照片 ID 可从 `manifest` 或旧报告的「错误样本」查到。删除已划分的照片不会重排其余照片的 train/val/test 归属；如果某类因此缺少某个划分，`train.py` 会要求补数据。历史 `runs/` 报告里的错误样本缩略图是训练时复制过去的副本，删除原图不影响旧报告。手机端已经上传过的照片不会因为电脑端删除而重新上传。

原图在电脑入库时统一 EXIF 方向、转成 RGB 并保存 JPEG；SQLite 保留每张照片的独立元数据，不依赖文件夹名。手机先将图片长边采样到不超过约 1600 像素，统一方向，再保存上传。

## 开发验证与接口

不依赖 TensorFlow 的测试（只需 Pillow）：

```bash
python -m unittest discover -s desktop/tests -v
python -m compileall -q desktop
```

覆盖相同照片重传、冲突标签、EXIF 方向、固定划分、新照片追加、划分失败回滚、口令验证、中文标签和模型包 HTTP 输出。HTTP 测试直接向处理器注入完整请求字节，不需要监听网络端口；不替代手机和局域网实测。

| 接口 | 请求 / 返回 |
| --- | --- |
| `GET /health` | 服务存活检查，无需口令 |
| `GET /labels` | `{"labels":["cat","dog"]}` |
| `GET /stats` | 各标签、划分的照片数量 |
| `POST /photos?label=...&captured_at=...` | 请求体为图片二进制；返回照片 ID，首次 201、重复 200 |
| `GET /model` | 已发布版本的 `bundle.zip`，未训练时返回 404 |

除 `/health` 外，请求头均需 `Authorization: Bearer <连接口令>`。上传最大 15 MB / 2500 万像素。

两端模型契约：EXIF 方向已校正的 RGB 图片 → 最近邻拉伸至 `160×160` → `[1,160,160,3]` float32，像素值 `0～255`。归一化写在模型内部；输出为与元数据标签顺序相同的 softmax 分数。App 使用 LiteRT 的 `org.tensorflow.lite.Interpreter` 接口。

当前代码验证范围：Python 语法检查及 7 项数据/HTTP 处理测试通过。Android 端已用 JDK 17、Gradle 8.9 编译 debug APK，并在 Android 16（API 37）模拟器上验证：主页两个按钮、训练页全部控件、识别页「拍照」和「从相册选择」两条路径的真实推理、旋转重建后的状态恢复、系统返回键与状态栏适配。尚未运行真实数据训练，也未在真机或局域网完成「上传 → 训练 → 下载 → 新照片识别」联调；首次在目标电脑执行训练、安装 App 后应补做这轮验收。
