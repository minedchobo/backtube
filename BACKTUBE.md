# 귤튜브 (GyulTube, 옛 이름 귤튜브)

화면을 꺼도 계속 재생되는 유튜브 앱. [NewPipe](https://github.com/TeamNewPipe/NewPipe) v0.29.3 을 바탕으로 만들었으며, NewPipe 와 같은 GPLv3 라이선스를 따른다.

## NewPipe 에서 바뀐 점
- 아래 탭: 홈(분류 칩) / 구독 / 보관함, 폰은 큰 카드, 태블릿은 여러 칸 그리드
- 구글(유튜브) 계정 연동: 구독 가져오기·동기화, 좋아요 표시한 동영상, 내 재생목록 (YouTube Data API)
- 앱 실행 시 새 버전 알림 + 앱 안에서 업데이트 (이 저장소의 Releases)
- 자동 재생 기본 켬, 서비스 전환·후원·업데이트 확인 팝업 제거

## 설치
[Releases](../../releases/latest) 에서 `BackTube.apk` 를 받아 설치한다.

## 새 버전 내기
1. `app/build.gradle.kts` 의 `versionCode`(+1)·`versionName` 올리기
2. `gradlew :app:assembleRelease`
3. 새 Release 에 `BackTube.apk` 와 `version.json` 을 올린다
   (`{"versionCode":N,"versionName":"x.y.z","apk":"https://github.com/minedchobo/backtube/releases/download/vX.Y.Z/BackTube.apk","notes":"…"}`)
   - apk 주소는 꼭 **태그 주소**(download/vX.Y.Z/)로. latest 주소는 GitHub 가 몇 분 캐시해서 옛 파일이 받아질 수 있음
   - 몇 버전을 건너뛴 사용자도 항상 latest 의 version.json 을 보므로 최신으로 바로 올라감
