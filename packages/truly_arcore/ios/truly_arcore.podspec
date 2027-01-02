#
# truly_arcore's iPhone side through CocoaPods, for a build with Swift
# Package Manager off (truly_arcore/Package.swift is the same code).
# ARKit's world tracking for the Camera's AR sphere (2026-12-16): the same
# channels and Dart API as Android's ARCore. AR stays optional: no
# UIRequiredDeviceCapabilities, iPhones without ARKit just do not see it.
#
Pod::Spec.new do |s|
  s.name             = 'truly_arcore'
  s.version          = '0.1.0'
  s.summary          = "ARKit world tracking for Truly Suite's AR sphere."
  s.homepage         = 'https://trulysuite.com'
  s.license          = { :type => 'Proprietary' }
  s.author           = { 'Truly Suite' => 'trulysuite.com' }
  s.source           = { :path => '.' }
  s.source_files     = 'truly_arcore/Sources/truly_arcore/**/*.swift'
  s.dependency 'Flutter'
  s.platform         = :ios, '13.0'
  s.frameworks       = 'ARKit', 'AVFoundation', 'CoreImage', 'CoreVideo', 'ImageIO'
  s.pod_target_xcconfig = { 'DEFINES_MODULE' => 'YES' }
  s.swift_version    = '5.0'
end
