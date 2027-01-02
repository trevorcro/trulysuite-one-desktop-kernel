# truly_audio_output on the iPhone through CocoaPods, for a build with Swift
# Package Manager off (Package.swift is the same code).
Pod::Spec.new do |s|
  s.name             = 'truly_audio_output'
  s.version          = '0.1.0'
  s.summary          = 'Where the sound plays: iOS route picker.'
  s.homepage         = 'https://trulysuite.com'
  s.license          = { :type => 'Proprietary' }
  s.author           = { 'Truly Suite' => 'trulysuite.com' }
  s.source           = { :path => '.' }
  s.source_files     = 'truly_audio_output/Sources/truly_audio_output/**/*.swift'
  s.resource_bundles = { 'truly_audio_output_privacy' => ['truly_audio_output/Sources/truly_audio_output/PrivacyInfo.xcprivacy'] }
  s.dependency 'Flutter'
  s.platform         = :ios, '15.0'
  s.swift_version    = '5.0'
end
