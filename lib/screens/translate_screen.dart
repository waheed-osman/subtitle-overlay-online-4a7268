import 'dart:async';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:provider/provider.dart';
import '../core/languages.dart';
import '../providers/app_provider.dart';
import '../services/native_service.dart';

/// شاشة الترجمة اللحظية: تدعم الوضع الأونلاين (Groq Whisper + AI) والأوفلاين (Vosk) على الهاتف والشاشة.
class TranslateScreen extends StatefulWidget {
  const TranslateScreen({super.key});

  @override
  State<TranslateScreen> createState() => _TranslateScreenState();
}

class _TranslateScreenState extends State<TranslateScreen>
    with WidgetsBindingObserver {
  final TextEditingController _name = TextEditingController();
  final TextEditingController _apiKey = TextEditingController();
  bool _hideKey = true;
  bool _keyLoaded = false;
  String _keyServerUrl = '';
  String _keyServerErr = '';
  Timer? _keyPoll;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (mounted) {
        final p = context.read<AppProvider>();
        p.refreshPermissions();
        p.checkModelStatus();
        if (!_keyLoaded && p.config.groqApiKey.isNotEmpty) {
          _apiKey.text = p.config.groqApiKey;
          _keyLoaded = true;
        }
      }
    });
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    _name.dispose();
    _keyPoll?.cancel();
    if (_keyServerUrl.isNotEmpty) {
      NativeService.stopKeyServer();
    }
    _apiKey.dispose();
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) {
      final p = context.read<AppProvider>();
      p.refreshPermissions();
      p.checkModelStatus();
    }
  }

  Future<void> _pasteFromClipboard(AppProvider provider) async {
    final data = await Clipboard.getData(Clipboard.kTextPlain);
    final txt = (data?.text ?? '').trim();
    if (!mounted) return;
    if (txt.isEmpty) {
      ScaffoldMessenger.of(context).showSnackBar(
        const SnackBar(
          content: Text('الحافظة فارغة — استخدم زر «استلام من الموبايل (واي فاي)»'),
        ),
      );
      return;
    }
    _apiKey.text = txt;
    _keyLoaded = true;
    await provider.updateConfig(provider.config.copyWith(groqApiKey: txt));
    if (!mounted) return;
    ScaffoldMessenger.of(context).showSnackBar(
      const SnackBar(content: Text('تم لصق وحفظ مفتاح Groq بنجاح')),
    );
  }

  Future<void> _toggleKeyServer(AppProvider provider) async {
    if (_keyServerUrl.isNotEmpty) {
      _keyPoll?.cancel();
      _keyPoll = null;
      await NativeService.stopKeyServer();
      if (mounted) {
        setState(() {
          _keyServerUrl = '';
          _keyServerErr = '';
        });
      }
      return;
    }
    setState(() => _keyServerErr = '');
    try {
      final url = await NativeService.startKeyServer();
      if (!mounted) return;
      setState(() => _keyServerUrl = url);
      _keyPoll?.cancel();
      _keyPoll = Timer.periodic(const Duration(milliseconds: 1200), (t) async {
        final st = await NativeService.keyServerStatus();
        final k = (st['key'] ?? '').toString().trim();
        if (k.isNotEmpty) {
          t.cancel();
          _keyPoll = null;
          if (!mounted) return;
          _apiKey.text = k;
          _keyLoaded = true;
          setState(() {
            _keyServerUrl = '';
            _keyServerErr = '';
          });
          await provider.updateConfig(provider.config.copyWith(groqApiKey: k));
          if (!mounted) return;
          ScaffoldMessenger.of(context).showSnackBar(
            const SnackBar(
              content: Text('تم استلام وحفظ مفتاح Groq من الموبايل بنجاح'),
            ),
          );
        } else if (st['running'] != true && mounted) {
          t.cancel();
          _keyPoll = null;
          setState(() => _keyServerUrl = '');
        }
      });
    } catch (e) {
      if (!mounted) return;
      setState(() {
        _keyServerErr = e.toString().replaceFirst('Exception: ', '');
      });
    }
  }

  @override
  Widget build(BuildContext context) {
    final provider = context.watch<AppProvider>();
    final config = provider.config;
    final busy = provider.isRunning || provider.isPreparing;
    if (!_keyLoaded && config.groqApiKey.isNotEmpty && _apiKey.text.isEmpty) {
      _apiKey.text = config.groqApiKey;
      _keyLoaded = true;
    }

    return Scaffold(
      appBar: AppBar(
        title: Text(provider.isTv
            ? 'مترجم الشاشة أونلاين (وضع التلفاز)'
            : 'مترجم الشاشة أونلاين'),
      ),
      body: ListView(
        padding: EdgeInsets.symmetric(
          horizontal: provider.isTv ? 32 : 16,
          vertical: 16,
        ),
        children: [
          Card(
            child: Padding(
              padding: const EdgeInsets.all(16),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.stretch,
                children: [
                  SwitchListTile(
                    contentPadding: EdgeInsets.zero,
                    title: const Text(
                      'الوضع الأونلاين الفائق (Groq Whisper)',
                      style: TextStyle(fontWeight: FontWeight.bold),
                    ),
                    subtitle: const Text(
                      'موصى به للشاشات وأفلام الـ AI — بدون تحميل نماذج أو استهلاك مساحة',
                      style: TextStyle(fontSize: 12),
                    ),
                    value: config.onlineMode,
                    onChanged: busy
                        ? null
                        : (v) => provider
                            .updateConfig(config.copyWith(onlineMode: v)),
                  ),
                  if (config.onlineMode) ...[
                    const SizedBox(height: 10),
                    TextField(
                      controller: _apiKey,
                      enabled: !busy,
                      obscureText: _hideKey,
                      textDirection: TextDirection.ltr,
                      onChanged: (v) => provider.updateConfig(
                        config.copyWith(groqApiKey: v.trim()),
                      ),
                      decoration: InputDecoration(
                        labelText: 'مفتاح Groq API (مجاني من console.groq.com)',
                        hintText: 'gsk_...',
                        prefixIcon: const Icon(Icons.key),
                        suffixIcon: IconButton(
                          icon: Icon(
                            _hideKey ? Icons.visibility : Icons.visibility_off,
                          ),
                          onPressed: () =>
                              setState(() => _hideKey = !_hideKey),
                        ),
                        border: const OutlineInputBorder(),
                      ),
                    ),
                    const SizedBox(height: 10),
                    Wrap(
                      spacing: 8,
                      runSpacing: 8,
                      children: [
                        OutlinedButton.icon(
                          onPressed: busy ? null : () => _pasteFromClipboard(provider),
                          icon: const Icon(Icons.content_paste, size: 18),
                          label: const Text('لصق من الحافظة'),
                        ),
                        FilledButton.tonalIcon(
                          onPressed: busy ? null : () => _toggleKeyServer(provider),
                          icon: Icon(
                            _keyServerUrl.isNotEmpty ? Icons.stop_circle : Icons.wifi,
                            size: 18,
                          ),
                          label: Text(
                            _keyServerUrl.isNotEmpty
                                ? 'إيقاف الاستلام'
                                : 'استلام من الموبايل (واي فاي)',
                          ),
                        ),
                      ],
                    ),
                    if (_keyServerUrl.isNotEmpty) ...[
                      const SizedBox(height: 10),
                      Container(
                        padding: const EdgeInsets.all(14),
                        decoration: BoxDecoration(
                          color: Colors.blueGrey.shade900,
                          borderRadius: BorderRadius.circular(12),
                          border: Border.all(color: Colors.cyanAccent, width: 1.5),
                        ),
                        child: Column(
                          crossAxisAlignment: CrossAxisAlignment.stretch,
                          children: [
                            const Text(
                              'افتح العنوان ده في متصفح موبايلك (نفس الواي فاي) والصق المفتاح:',
                              style: TextStyle(fontSize: 13),
                            ),
                            const SizedBox(height: 6),
                            SelectableText(
                              _keyServerUrl,
                              textDirection: TextDirection.ltr,
                              textAlign: TextAlign.center,
                              style: const TextStyle(
                                fontSize: 22,
                                fontWeight: FontWeight.bold,
                                color: Colors.cyanAccent,
                              ),
                            ),
                            const SizedBox(height: 4),
                            const Text(
                              'في انتظار الإرسال من الموبايل... بمجرد ما تضغط إرسال هيتحفظ تلقائياً.',
                              textAlign: TextAlign.center,
                              style: TextStyle(fontSize: 12, color: Colors.white70),
                            ),
                          ],
                        ),
                      ),
                    ],
                    if (_keyServerErr.isNotEmpty) ...[
                      const SizedBox(height: 6),
                      Text(
                        _keyServerErr,
                        style: const TextStyle(color: Colors.orangeAccent, fontSize: 12),
                      ),
                    ],
                  ],
                  const SizedBox(height: 14),
                  TextField(
                    controller: _name,
                    enabled: !busy,
                    decoration: const InputDecoration(
                      labelText: 'اسم الفيلم (لاسم ملف الترجمة)',
                      prefixIcon: Icon(Icons.movie),
                      border: OutlineInputBorder(),
                    ),
                  ),
                  const SizedBox(height: 14),
                  _langBox(
                    label: 'لغة الفيلم الأصلية (السمع)',
                    value: safeLang(sourceLangs, config.sourceLang, 'en'),
                    items: sourceLangs,
                    enabled: !busy,
                    onChanged: (v) =>
                        provider.updateConfig(config.copyWith(sourceLang: v)),
                  ),
                  const SizedBox(height: 14),
                  _modelSelectionBox(context, provider, busy),
                  const SizedBox(height: 12),
                  InputDecorator(
                    decoration: const InputDecoration(
                      labelText: 'لغة الترجمة العائمة',
                      border: OutlineInputBorder(),
                    ),
                    child: const Row(
                      mainAxisAlignment: MainAxisAlignment.spaceBetween,
                      children: [
                        Text(
                          'اللغة العربية (حصرياً)',
                          style: TextStyle(
                            fontWeight: FontWeight.bold,
                            color: Colors.cyanAccent,
                          ),
                        ),
                        Icon(Icons.lock, size: 16, color: Colors.grey),
                      ],
                    ),
                  ),
                ],
              ),
            ),
          ),
          const SizedBox(height: 12),
          if (config.onlineMode)
            Card(
              child: ListTile(
                leading: Icon(
                  config.groqApiKey.trim().isNotEmpty
                      ? Icons.cloud_done
                      : Icons.vpn_key,
                  color: config.groqApiKey.trim().isNotEmpty
                      ? Colors.greenAccent
                      : Colors.orangeAccent,
                ),
                title: Text(
                  config.groqApiKey.trim().isNotEmpty
                      ? 'الوضع الأونلاين جاهز — لا يحتاج تحميل نماذج'
                      : 'مطلوب إدخال مفتاح Groq API',
                ),
                subtitle: const Text(
                  'يعزل كلام أفلام الـ AI والموسيقى بدقة عالية عبر Whisper large-v3-turbo',
                ),
              ),
            )
          else
            Card(
              child: ListTile(
                leading: Icon(
                  provider.modelReady
                      ? Icons.check_circle
                      : Icons.cloud_download,
                  color: provider.modelReady
                      ? Colors.greenAccent
                      : Colors.orangeAccent,
                ),
                title: Text(provider.modelReady
                    ? 'نموذج ${langName(sourceLangs, config.sourceLang)} جاهز أوفلاين'
                    : 'نموذج ${langName(sourceLangs, config.sourceLang)} غير محمّل'),
                subtitle: Text(provider.modelReady
                    ? 'الحجم: ${provider.modelSizeMb.toStringAsFixed(1)} ميجا • مساحة حرة: ${provider.freeSpaceMb} ميجا'
                    : 'سيتم تحميله مرة واحدة عند البدء • مساحة حرة: ${provider.freeSpaceMb} ميجا'),
                trailing: provider.modelReady && !busy
                    ? TextButton.icon(
                        onPressed: () => provider.deleteCurrentModel(),
                        icon: const Icon(Icons.refresh, size: 18),
                        label: const Text('إعادة تحميل'),
                      )
                    : null,
              ),
            ),
          const SizedBox(height: 16),
          if (provider.isPreparing)
            Card(
              child: Padding(
                padding: const EdgeInsets.all(16),
                child: Column(
                  children: [
                    LinearProgressIndicator(
                      value: provider.progressPercent > 0
                          ? provider.progressPercent / 100.0
                          : null,
                    ),
                    const SizedBox(height: 8),
                    Text(
                        '${provider.progressLabel}  ${provider.progressPercent}%'),
                  ],
                ),
              ),
            ),
          if (provider.isRunning && provider.silenceWarning)
            const Card(
              child: ListTile(
                leading: Icon(Icons.volume_off, color: Colors.orangeAccent),
                title: Text('لم يصل صوت من مشغل الفيديو'),
                subtitle: Text(
                    'بعض تطبيقات البث (مثل Netflix/Prime) تمنع التقاط الصوت بسبب حماية DRM. جرّب مشغلاً محلياً أو يوتيوب.'),
              ),
            ),
          SizedBox(
            height: 54,
            child: provider.isRunning
                ? FilledButton.icon(
                    onPressed: provider.stopTranslation,
                    style: FilledButton.styleFrom(
                      backgroundColor: Colors.red.shade700,
                    ),
                    icon: const Icon(Icons.stop),
                    label: const Text('إيقاف وحفظ الترجمة العربية'),
                  )
                : FilledButton.icon(
                    onPressed: provider.isPreparing
                        ? null
                        : () => provider.startTranslation(_name.text),
                    icon: const Icon(Icons.play_arrow),
                    label: const Text('ابدأ الترجمة الفورية بالعربية'),
                  ),
          ),
          const SizedBox(height: 12),
          if (provider.message.isNotEmpty)
            Card(
              child: Padding(
                padding: const EdgeInsets.all(14),
                child: Text(provider.message),
              ),
            ),
          if (provider.isRunning && provider.liveText.isNotEmpty)
            Card(
              child: Padding(
                padding: const EdgeInsets.all(14),
                child: Text(
                  'آخر ترجمة عربية: ${provider.liveText}',
                  style: const TextStyle(color: Colors.cyanAccent),
                ),
              ),
            ),
          if (provider.savedPath.isNotEmpty)
            Card(
              child: ListTile(
                leading: const Icon(Icons.save_alt, color: Colors.greenAccent),
                title: const Text('ملف الترجمة العربي (SRT)'),
                subtitle: Text(provider.savedPath),
              ),
            ),
        ],
      ),
    );
  }

  Widget _modelSelectionBox(
      BuildContext context, AppProvider provider, bool enabled) {
    final currentModel = translationModels.firstWhere(
      (m) => m.id == provider.config.translationModelId,
      orElse: () => translationModels.first,
    );

    return InputDecorator(
      decoration: const InputDecoration(
        labelText: 'نمط الترجمة الفورية',
        border: OutlineInputBorder(),
      ),
      child: DropdownButtonHideUnderline(
        child: DropdownButton<String>(
          value: currentModel.id,
          isExpanded: true,
          itemHeight: null,
          selectedItemBuilder: (context) => [
            for (final m in translationModels)
              Align(
                alignment: AlignmentDirectional.centerStart,
                child: Text(
                  m.name,
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                  style: const TextStyle(
                    fontWeight: FontWeight.bold,
                    fontSize: 14,
                  ),
                ),
              ),
          ],
          items: [
            for (final m in translationModels)
              DropdownMenuItem<String>(
                value: m.id,
                child: Padding(
                  padding: const EdgeInsets.symmetric(vertical: 6),
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      Text(
                        m.name,
                        style: const TextStyle(
                          fontWeight: FontWeight.bold,
                          fontSize: 14,
                        ),
                      ),
                      const SizedBox(height: 2),
                      Text(
                        m.description,
                        style: const TextStyle(fontSize: 11, color: Colors.grey),
                        maxLines: 2,
                        overflow: TextOverflow.ellipsis,
                      ),
                    ],
                  ),
                ),
              ),
          ],
          onChanged: enabled
              ? (v) {
                  if (v != null) {
                    provider.updateConfig(
                        provider.config.copyWith(translationModelId: v));
                  }
                }
              : null,
        ),
      ),
    );
  }

  Widget _langBox({
    required String label,
    required String value,
    required List<Lang> items,
    required bool enabled,
    required void Function(String) onChanged,
  }) {
    return InputDecorator(
      decoration: InputDecoration(
        labelText: label,
        border: const OutlineInputBorder(),
      ),
      child: DropdownButtonHideUnderline(
        child: DropdownButton<String>(
          value: value,
          isExpanded: true,
          items: [
            for (final l in items)
              DropdownMenuItem<String>(value: l.code, child: Text(l.name)),
          ],
          onChanged: enabled
              ? (v) {
                  if (v != null) onChanged(v);
                }
              : null,
        ),
      ),
    );
  }
}
