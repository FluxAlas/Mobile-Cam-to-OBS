#include <obs-module.h>

OBS_DECLARE_MODULE()
OBS_MODULE_USE_DEFAULT_LOCALE("mobile-cam-to-obs", "en-US")

extern struct obs_source_info mobile_cam_source_info;

bool obs_module_load(void)
{
	obs_register_source(&mobile_cam_source_info);
	blog(LOG_INFO, "[mobile-cam-to-obs] Plugin v1.1.1 loaded (zero-watermark MCAM v1)");
	return true;
}

void obs_module_unload(void)
{
	blog(LOG_INFO, "[mobile-cam-to-obs] Plugin unloaded");
}
