import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';
import '../../core/router/deferred_screens.dart';
import '../../core/theme/app_colors.dart';
import '../../features/auth/domain/user_model.dart';
import '../../features/auth/presentation/auth_provider.dart';

class SplashScreen extends ConsumerStatefulWidget {
  const SplashScreen({super.key});

  @override
  ConsumerState<SplashScreen> createState() => _SplashScreenState();
}

class _SplashScreenState extends ConsumerState<SplashScreen> {
  @override
  void initState() {
    super.initState();
    _navigate();
  }

  Future<void> _navigate() async {
    // 세션 복원(토큰 검증 + 필요 시 리프레시)이 끝나는 대로 넘어간다. 0.3초 최소 대기는
    // 로딩 화면이 한두 프레임만 번쩍이고 사라지지 않게 하는 용도일 뿐이라 길게 잡지 않는다.
    final results = await Future.wait([
      _resolveUser(),
      Future.delayed(const Duration(milliseconds: 300)),
    ]);
    if (!mounted) return;

    final user = results[0] as UserModel?;
    if (user == null) {
      context.go('/login');
    } else {
      context.go('/owner/home');
    }
  }

  Future<UserModel?> _resolveUser() async {
    try {
      final user = await ref.read(authStateProvider.future);
      // 로그인된 걸 알게 된 즉시 사장 화면 코드를 받아둔다 — 로딩 화면에서 받아두면
      // 화면 전환 직후 스피너가 한 번 더 뜨지 않는다.
      // 실패해도 무시: 실제 화면 진입 시 DeferredScreen이 다시 시도한다.
      if (user != null) {
        await preloadLanding().catchError((_) {});
      }
      return user;
    } catch (_) {
      return null;
    }
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      backgroundColor: AppColors.primary,
      body: const Center(
        child: Column(
          mainAxisAlignment: MainAxisAlignment.center,
          children: [
            Icon(Icons.work_outline, size: 72, color: Colors.white),
            SizedBox(height: 16),
            Text(
              '로딩중...',
              style: TextStyle(
                color: Colors.white,
                fontSize: 28,
                fontWeight: FontWeight.bold,
              ),
            ),
          ],
        ),
      ),
    );
  }
}
